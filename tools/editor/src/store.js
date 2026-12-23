// 작업 공간: 열린 파일들, 저장소 폴더, 편집 이력, 검증 결과
import { parseYaml, toText, yamlErrors } from './yamlio.js';
import { createValidator, buildContext, KIND_TO_SCHEMA } from './validate.js';
import { makeResolver } from './schema.js';

// 노선은 서비스 에디터의 저장 폴더(YAML/routes)와 저장소 최상위(routes) 두 곳에서 읽고, 새 노선은 YAML/routes에 저장한다
export const REPO_DIRS = ['templates', 'examples', 'YAML/routes', 'routes', 'relay-hubs', 'lockers'];
export const KIND_DIR = { MissionTemplate: 'templates', MissionSpec: 'examples', Route: 'YAML/routes', RelayHubSet: 'relay-hubs', LockerSet: 'lockers' };

let nextId = 1;
const listeners = new Set();

export const ws = {
  files: [], // { id, path, original, doc, rev, savedText, handle, source: 'folder'|'bundled'|'upload'|'new', history: [], future: [] }
  activeId: null,
  dir: null, // FileSystemDirectoryHandle
  dirName: '',
  schemas: null,
  schemaSource: '내장',
  validator: null,
  resolver: null,
  message: null, // { kind: 'ok'|'warn'|'err', text }
  tick: 0,
};

export function subscribe(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}
export function emit() {
  ws.tick++;
  ctxCache = null;
  for (const fn of listeners) fn(ws.tick);
}
export function notify(text, kind = 'ok') {
  ws.message = { text, kind, at: Date.now() };
  emit();
}

export function setSchemas(schemas, source) {
  ws.schemas = schemas;
  ws.schemaSource = source;
  ws.validator = createValidator(schemas);
  ws.resolver = makeResolver(schemas);
}

function makeFile(path, text, source, handle) {
  const doc = parseYaml(text);
  // 읽기만 하고 고치지 않았으면 '바뀜'이 아니도록, 기준 텍스트도 같은 방식으로 만든다
  const baseline = doc.errors.length ? text : toText(parseYaml(text), text);
  return { id: nextId++, path, original: text, savedText: baseline, doc, rev: 0, handle, source, history: [], future: [], dataRev: -1, data: null };
}

export function fileData(f) {
  if (f.dataRev !== f.rev) {
    try {
      f.data = f.doc.errors.length ? null : f.doc.toJS();
    } catch {
      f.data = null;
    }
    f.dataRev = f.rev;
  }
  return f.data;
}
export const fileKind = (f) => (fileData(f) || {}).kind;
export const fileText = (f) => toText(f.doc, f.original);
export const isDirty = (f) => f.source === 'new' || fileText(f) !== f.savedText;

let ctxCache = null;
export function context() {
  if (!ctxCache) ctxCache = buildContext(ws.files.map((f) => ({ path: f.path, data: fileData(f) })));
  return ctxCache;
}

const errCache = new WeakMap();
export function fileErrors(f) {
  const c = errCache.get(f);
  if (c && c.rev === f.rev && c.tick === ws.tick) return c.errs;
  let errs;
  if (f.doc.errors.length) errs = yamlErrors(f.doc);
  else {
    try {
      errs = ws.validator.validate(fileData(f), context());
    } catch (e) {
      errs = [{ path: [], msg: '검증 중 오류: ' + e.message }];
    }
  }
  errCache.set(f, { rev: f.rev, tick: ws.tick, errs });
  return errs;
}

export const activeFile = () => ws.files.find((f) => f.id === ws.activeId) || null;

export function addFile(path, text, source, handle, activate = true) {
  const f = makeFile(path, text, source, handle);
  ws.files.push(f);
  if (activate) ws.activeId = f.id;
  emit();
  return f;
}

export function setActive(id) {
  ws.activeId = id;
  emit();
}

// 편집: fn(doc)으로 Document를 고친다. 연속 입력은 이력 한 칸으로 묶는다.
export function edit(f, fn, { group } = {}) {
  const before = toText(f.doc);
  const now = Date.now();
  const last = f.history[f.history.length - 1];
  if (!(group && last && last.group === group && now - last.at < 1500)) f.history.push({ text: before, group, at: now });
  else last.at = now;
  if (f.history.length > 200) f.history.shift();
  f.future = [];
  fn(f.doc);
  f.rev++;
  emit();
}

export function replaceText(f, text) {
  const doc = parseYaml(text);
  if (doc.errors.length) return yamlErrors(doc);
  f.history.push({ text: toText(f.doc), at: Date.now() });
  f.future = [];
  f.doc = doc;
  f.rev++;
  emit();
  return [];
}

export function undo(f) {
  const h = f.history.pop();
  if (!h) return;
  f.future.push({ text: toText(f.doc) });
  f.doc = parseYaml(h.text);
  f.rev++;
  emit();
}
export function redo(f) {
  const h = f.future.pop();
  if (!h) return;
  f.history.push({ text: toText(f.doc), at: 0 });
  f.doc = parseYaml(h.text);
  f.rev++;
  emit();
}

export function closeFile(f) {
  ws.files = ws.files.filter((x) => x !== f);
  if (ws.activeId === f.id) ws.activeId = ws.files[0]?.id ?? null;
  emit();
}

// ---------- 저장소 폴더 (Chrome, Edge의 File System Access API) ----------
export const canUseFolder = typeof window !== 'undefined' && 'showDirectoryPicker' in window;

async function subDir(dir, path, opts) {
  let h = dir;
  for (const part of path.split('/')) h = await h.getDirectoryHandle(part, opts);
  return h;
}

async function readDir(dir) {
  const schemas = {};
  try {
    const spec = await (await dir.getDirectoryHandle('spec')).getDirectoryHandle('schema');
    for await (const [name, h] of spec.entries()) {
      if (h.kind === 'file' && name.endsWith('.schema.json')) schemas[name] = JSON.parse(await (await h.getFile()).text());
    }
  } catch {
    /* 스키마 폴더가 없으면 내장 스키마를 쓴다 */
  }
  const files = [];
  for (const d of REPO_DIRS) {
    let sub;
    try {
      sub = await subDir(dir, d);
    } catch {
      continue;
    }
    const entries = [];
    for await (const [name, h] of sub.entries()) if (h.kind === 'file' && /\.ya?ml$/.test(name)) entries.push([name, h]);
    entries.sort((a, b) => a[0].localeCompare(b[0]));
    for (const [name, h] of entries) files.push({ path: `${d}/${name}`, text: await (await h.getFile()).text(), handle: h });
  }
  return { schemas, files };
}

export async function openFolder(dir) {
  if (!dir) dir = await window.showDirectoryPicker({ id: 'mission-repo', mode: 'readwrite' });
  const { schemas, files } = await readDir(dir);
  if (!files.length && !Object.keys(schemas).length) {
    notify(`'${dir.name}' 폴더에 templates/, examples/, routes/, relay-hubs/, lockers/ 폴더가 없습니다. Mission 저장소 폴더를 골라 주세요.`, 'warn');
    return;
  }
  const missing = Object.values(KIND_TO_SCHEMA).filter((n) => !schemas[n]);
  if (Object.keys(schemas).length && !missing.length && schemas['common.schema.json']) setSchemas(schemas, `${dir.name}/spec/schema`);
  // 폴더 파일로 작업 공간을 바꾼다 (저장 안 한 새 파일과 불러온 파일은 남긴다)
  ws.files = ws.files.filter((f) => f.source === 'new' || f.source === 'upload');
  ws.dir = dir;
  ws.dirName = dir.name;
  for (const x of files) ws.files.push(makeFile(x.path, x.text, 'folder', x.handle));
  ws.activeId = ws.files.find((f) => f.source === 'folder')?.id ?? ws.files[0]?.id ?? null;
  await rememberDir(dir);
  notify(`'${dir.name}' 폴더를 열었습니다. 파일 ${files.length}개, 스키마: ${ws.schemaSource}`);
}

export async function reopenLastFolder() {
  const dir = await recallDir();
  if (!dir) return false;
  const perm = await dir.requestPermission({ mode: 'readwrite' });
  if (perm !== 'granted') return false;
  await openFolder(dir);
  return true;
}

export async function saveFile(f) {
  const text = fileText(f);
  if (ws.dir && (f.source === 'new' || f.source === 'folder' || f.source === 'bundled')) {
    let handle = f.source === 'folder' ? f.handle : null;
    if (!handle) {
      const cut = f.path.lastIndexOf('/');
      const d = f.path.slice(0, Math.max(cut, 0));
      const name = f.path.slice(cut + 1);
      if (!name || !REPO_DIRS.includes(d)) throw new Error(`저장 위치는 ${REPO_DIRS.map((x) => x + '/').join(', ')} 중 하나여야 합니다: ${f.path}`);
      const sub = await subDir(ws.dir, d, { create: true });
      let exists = true;
      try {
        await sub.getFileHandle(name);
      } catch {
        exists = false;
      }
      if (exists && !window.confirm(`${f.path} 파일이 이미 있습니다. 덮어쓸까요?`)) return false;
      handle = await sub.getFileHandle(name, { create: true });
    }
    const w = await handle.createWritable();
    await w.write(text);
    await w.close();
    f.handle = handle;
    f.source = 'folder';
    f.savedText = text;
    notify(`${f.path} 저장했습니다.`);
    return true;
  }
  download(f.path.split('/').pop(), text);
  f.savedText = text;
  if (f.source === 'new') f.source = 'upload';
  notify(`${f.path.split('/').pop()} 파일로 내보냈습니다.`);
  return true;
}

export function download(name, text) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([text], { type: 'text/yaml;charset=utf-8' }));
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

// 마지막으로 연 폴더 기억 (IndexedDB)
function idb() {
  return new Promise((res, rej) => {
    const r = indexedDB.open('mission-editor', 1);
    r.onupgradeneeded = () => r.result.createObjectStore('kv');
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
}
async function rememberDir(dir) {
  try {
    const db = await idb();
    db.transaction('kv', 'readwrite').objectStore('kv').put(dir, 'lastDir');
  } catch {
    /* 기억 못 해도 동작에는 지장 없음 */
  }
}
export async function recallDir() {
  try {
    const db = await idb();
    return await new Promise((res) => {
      const r = db.transaction('kv').objectStore('kv').get('lastDir');
      r.onsuccess = () => res(r.result || null);
      r.onerror = () => res(null);
    });
  } catch {
    return null;
  }
}
