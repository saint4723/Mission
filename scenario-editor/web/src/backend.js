// 파일을 읽고 쓰는 곳. 세 가지 방식이 있다.
// 1) 로컬 서버(Spring Boot): 저장소 폴더를 서버가 읽고 쓴다. 서술로 만들기도 서버가 한다.
// 2) 브라우저 폴더 열기(File System Access API, Chrome·Edge): 내 컴퓨터의 저장소 폴더에 바로 저장한다.
// 3) 아무것도 없으면 내려받기로 저장한다 (GitHub Pages에서 처음 열었을 때).
import { FOLDERS } from './kinds.js';

export async function detectServer() {
  try {
    const ctl = new AbortController();
    const t = setTimeout(() => ctl.abort(), 1500);
    const r = await fetch('api/capabilities', { signal: ctl.signal, headers: { Accept: 'application/json' } });
    clearTimeout(t);
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) return null;
    const c = await r.json();
    return c && c.server === 'mission-service-editor' ? { type: 'server', ...c } : null;
  } catch {
    return null;
  }
}

async function json(r) {
  const body = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(body.message || body.error || `서버 오류 ${r.status}`);
  return body;
}

export const server = {
  async list() {
    return (await json(await fetch('api/files'))).files;
  },
  async schemas() {
    return (await json(await fetch('api/schemas'))).schemas;
  },
  async save(path, text) {
    return json(await fetch('api/files', { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path, text }) }));
  },
  // text: 화면이 읽었던 내용. 그 사이 바뀌었으면 서버가 지우지 않는다
  async remove(path, text) {
    return json(await fetch('api/files', { method: 'DELETE', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path, text }) }));
  },
  // 저장 폴더 바꾸기 (빈 값이면 처음 저장소로). 바뀐 capabilities를 돌려준다
  async switchRepo(path) {
    return json(await fetch('api/repo', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path }) }));
  },
  // 서버 컴퓨터에 폴더 선택 창을 띄운다 → { path } 또는 { cancelled: true }
  async browse() {
    return json(await fetch('api/repo/browse', { method: 'POST' }));
  },
  async generate(req) {
    return json(await fetch('api/generate', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(req) }));
  },
};

export const canUseFolder = () => typeof window !== 'undefined' && 'showDirectoryPicker' in window;

// 폴더를 골라 저장소 파일과 스키마를 읽는다
export async function openFolder() {
  const dir = await window.showDirectoryPicker({ id: 'mission-repo', mode: 'readwrite' });
  const files = [];
  for (const folder of FOLDERS) {
    let sub = dir;
    for (const part of folder.split('/')) sub = sub && (await child(sub, part));
    if (!sub) continue;
    for await (const [name, h] of sub.entries()) {
      if (h.kind === 'file' && /\.ya?ml$/.test(name)) files.push({ path: `${folder}/${name}`, text: await (await h.getFile()).text() });
    }
  }
  let schemas = null;
  const spec = await child(dir, 'spec');
  const schemaDir = spec && (await child(spec, 'schema'));
  if (schemaDir) {
    schemas = {};
    for await (const [name, h] of schemaDir.entries()) {
      if (h.kind === 'file' && name.endsWith('.schema.json')) schemas[name] = JSON.parse(await (await h.getFile()).text());
    }
  }
  if (!schemas && !files.length) throw new Error('임무 정의 저장소 폴더가 아닙니다 (spec/schema/, routes/, YAML/ 등이 없음)');
  return { type: 'folder', name: dir.name, dir, files, schemas };
}

async function child(dir, name) {
  try {
    return await dir.getDirectoryHandle(name);
  } catch {
    return null;
  }
}

export async function saveToFolder(dir, path, text) {
  const parts = path.split('/');
  let d = dir;
  for (const p of parts.slice(0, -1)) d = await d.getDirectoryHandle(p, { create: true });
  const fh = await d.getFileHandle(parts.at(-1), { create: true });
  const w = await fh.createWritable();
  await w.write(text);
  await w.close();
}

async function folderOf(dir, path) {
  let d = dir;
  for (const p of path.split('/').slice(0, -1)) d = await d.getDirectoryHandle(p);
  return d;
}
export async function readFromFolder(dir, path) {
  return (await (await (await folderOf(dir, path)).getFileHandle(path.split('/').at(-1))).getFile()).text();
}
export async function removeFromFolder(dir, path) {
  await (await folderOf(dir, path)).removeEntry(path.split('/').at(-1));
}

export function download(path, text) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([text], { type: 'text/yaml;charset=utf-8' }));
  a.download = path.split('/').pop();
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

export function pickLocalFiles() {
  return new Promise((resolve) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = '.yaml,.yml';
    input.multiple = true;
    input.onchange = async () => {
      const out = [];
      for (const f of input.files) out.push({ name: f.name, text: await f.text() });
      resolve(out);
    };
    input.click();
  });
}
