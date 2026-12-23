// 내려받기 대신 고른 폴더(내 컴퓨터의 저장소)에 바로 쓰기. Chrome·Edge의 File System Access API를 쓴다.
// 고른 폴더는 IndexedDB에 기억해 다음에 열어도 다시 묻지 않는다 (브라우저가 쓰기 허락만 한 번 더 물을 수 있음).
import { canUseFolder } from './backend.js';

const DB = 'mission-editor';
const STORE = 'handles';
const KEY = 'save-dir';

function db() {
  return new Promise((resolve, reject) => {
    const r = indexedDB.open(DB, 1);
    r.onupgradeneeded = () => r.result.createObjectStore(STORE);
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
}
async function idb(mode, fn) {
  const d = await db();
  return new Promise((resolve, reject) => {
    const tx = d.transaction(STORE, mode);
    const req = fn(tx.objectStore(STORE));
    tx.oncomplete = () => resolve(req?.result);
    tx.onerror = () => reject(tx.error);
  });
}

export async function rememberedDir() {
  if (!canUseFolder()) return null;
  try {
    return (await idb('readonly', (s) => s.get(KEY))) || null;
  } catch {
    return null;
  }
}
export const forgetDir = () => idb('readwrite', (s) => s.delete(KEY));

async function looksLikeRepo(dir) {
  for (const name of ['spec', 'YAML', 'services', 'routes', 'fleet']) {
    try {
      await dir.getDirectoryHandle(name);
      return true;
    } catch {
      /* 없음 */
    }
  }
  return false;
}

// 저장 폴더를 고른다. 저장소 최상위(C:\work\Mission 같은 곳)를 고르면 파일이 services/, routes/ 등 제자리에 들어간다
export async function pickSaveDir() {
  for (;;) {
    const dir = await window.showDirectoryPicker({ id: 'mission-repo', mode: 'readwrite' });
    if (dir.name.toLowerCase() !== 'mission' && !(await looksLikeRepo(dir))) {
      const ok = confirm(`‘${dir.name}’ 폴더에는 spec/, services/, routes/ 같은 저장소 폴더가 없습니다.\n저장소 최상위 폴더(예: C:\\work\\Mission)를 골라야 파일이 제자리에 들어갑니다.\n\n[확인] 그래도 여기에 저장 (services/ 등 하위 폴더를 만듭니다)\n[취소] 다시 고르기`);
      if (!ok) continue;
    }
    await idb('readwrite', (s) => s.put(dir, KEY));
    return dir;
  }
}

// 고른 폴더 안에서 경로를 맞춘다. 저장소 최상위(spec/ 또는 YAML/ 있음)면 그대로,
// YAML 폴더 자체를 골랐으면 앞의 YAML/을 뗀다 (C:\\Work\\Mission\\YAML\\services\\x.yaml)
export async function pathInDir(dir, path) {
  if (!path.startsWith('YAML/')) return path;
  for (const name of ['spec', 'YAML']) {
    try {
      await dir.getDirectoryHandle(name);
      return path;
    } catch {
      /* 없음 */
    }
  }
  return path.slice('YAML/'.length);
}

// 기억한 폴더를 쓸 수 있게 한다 (허락이 풀렸으면 다시 묻는다). 없으면 고르게 한다
export async function ensureSaveDir() {
  const dir = await rememberedDir();
  if (dir) {
    const opts = { mode: 'readwrite' };
    if ((await dir.queryPermission(opts)) === 'granted' || (await dir.requestPermission(opts)) === 'granted') return dir;
  }
  return pickSaveDir();
}
