// 저장: 로컬 서버면 저장소 폴더에, 폴더를 열었으면 그 폴더에, GitHub에 연결했으면 커밋으로, 아니면 내려받기
import { state, edit, undoIn, closeFile, isDirty, markSaved, notify, setBackend } from './store.js';
import { server, saveToFolder, readFromFolder, removeFromFolder, download } from './backend.js';
import { commitFiles } from './github.js';
import { ensureSaveDir, pathInDir } from './savedir.js';
import { canUseFolder } from './backend.js';

export async function save(f, { quiet = false } = {}) {
  const b = state.backend || { type: 'bundled' };
  if (b.type === 'github') return saveToGitHub([f]);
  if (b.type === 'bundled' && canUseFolder()) return saveToPickedDir([f]);
  try {
    if (b.type === 'server') await server.save(f.path, f.text);
    else if (b.type === 'folder') await saveToFolder(b.dir, f.path, f.text);
    else {
      download(f.path, f.text);
      markSaved(f.path);
      if (!quiet) notify(`${f.path.split('/').pop()}을 내려받았습니다. 저장소의 ${f.path}에 넣으세요.`, 'ok');
      return true;
    }
    markSaved(f.path);
    if (!quiet) notify(`${f.path} 저장함`, 'ok');
    return true;
  } catch (e) {
    notify(`저장 실패 (${f.path}): ${e.message}`, 'error');
    return false;
  }
}

// 고친 파일을 모두 저장한다. paths를 주면 그 파일들만
export async function saveAll(paths) {
  const list = state.files.filter((f) => isDirty(f) && (!paths || paths.includes(f.path)));
  if (!list.length) return notify('저장할 변경이 없습니다', 'info');
  const b = state.backend || { type: 'bundled' };
  if (b.type === 'github') return saveToGitHub(list);
  if (b.type === 'bundled' && canUseFolder()) return saveToPickedDir(list);
  let ok = 0;
  for (const f of list) if (await save(f, { quiet: true })) ok++;
  if (ok) notify(b.type === 'bundled' ? `파일 ${ok}개를 내려받았습니다. 저장소의 같은 경로에 넣으세요: ${list.map((f) => f.path).join(', ')}` : `파일 ${ok}개 저장함: ${list.map((f) => f.path).join(', ')}`, 'ok');
}

// GitHub: 고친 파일을 커밋 하나로 올린다
async function saveToGitHub(list) {
  const b = state.backend;
  if (b.busy) return false;
  setBackend({ ...b, busy: true });
  const names = list.map((f) => f.path);
  const message = `에디터에서 저장: ${names[0]}${names.length > 1 ? ` 외 ${names.length - 1}개` : ''}\n\n${names.join('\n')}`;
  let known = { ...b.shas };
  try {
    let r = await commitFiles(b.conn, known, list, message);
    if (r.conflicts) {
      const ok = confirm(
        `다른 곳(다른 PC 등)에서 먼저 바뀐 파일이 있습니다:\n${r.conflicts.join('\n')}\n\n[확인] 내가 고친 내용으로 덮어씁니다.\n[취소] 저장하지 않습니다. 그 파일을 다른 곳에서 고친 내용이 필요하면 ‘GitHub’ 메뉴의 ‘최신 불러오기’로 받으세요.`,
      );
      if (!ok) {
        notify(`저장하지 않았습니다. 먼저 바뀐 파일: ${r.conflicts.join(', ')}`, 'info');
        return false;
      }
      known = { ...known, ...r.remote };
      r = await commitFiles(b.conn, known, list, message);
      if (r.conflicts) throw new Error(`그 사이 또 바뀌었습니다: ${r.conflicts.join(', ')}`);
    }
    for (const f of list) markSaved(f.path);
    setBackend({ ...state.backend, shas: { ...known, ...r.shas }, lastCommit: r.url });
    notify(`GitHub에 저장함 (${b.conn.repo} · ${b.conn.branch}): ${names.join(', ')}`, 'ok');
    return true;
  } catch (e) {
    notify(`GitHub 저장 실패: ${e.message}`, 'error');
    return false;
  } finally {
    setBackend({ ...state.backend, busy: false });
  }
}

// 브라우저 단독: 처음 한 번 고른 폴더(내 저장소)의 제 경로에 쓴다
async function saveToPickedDir(list) {
  let dir;
  try {
    dir = await ensureSaveDir();
  } catch (e) {
    if (e.name === 'AbortError') notify('저장 폴더를 고르지 않아 저장하지 않았습니다', 'info');
    else notify(`저장 폴더를 열지 못했습니다: ${e.message}`, 'error');
    return false;
  }
  setBackend({ ...state.backend, saveDir: dir.name });
  const done = [];
  for (const f of list) {
    try {
      const p = await pathInDir(dir, f.path);
      await saveToFolder(dir, p, f.text);
      markSaved(f.path);
      done.push(p);
    } catch (e) {
      notify(`저장 실패 (${f.path}): ${e.message}`, 'error');
      return false;
    }
  }
  notify(`${dir.name} 폴더에 저장함: ${done.join(', ')}`, 'ok');
  return true;
}

// 파일 합치기를 할 수 있는 연결인지. 브라우저 단독은 화면의 내용이 내 컴퓨터의 파일과 다를 수 있어 하지 않는다
export const canMerge = () => ['server', 'folder', 'github'].includes(state.backend?.type);

// 차량 등록 파일들을 target 하나로 합쳐 바로 저장하고 나머지 파일을 지운다.
// 거점과 차량의 id는 그대로라 배정과 서비스는 고칠 것이 없다. id가 겹치면 화면이 먼저 정리하게 한다.
export async function mergeFleets(target, others) {
  const b = state.backend;
  if (b.busy) return false;
  const all = [target, ...others];
  const old = others.filter((f) => !f.isNew); // 저장한 적이 없는 파일은 지울 것도 없다
  setBackend({ ...b, busy: true });
  let merged = false;
  let written = false;
  let fresh = {};
  try {
    // 읽은 뒤에 다른 곳에서 바뀐 파일이 있으면 그 내용을 잃지 않도록 멈춘다 (GitHub는 commitFiles가 비교한다)
    if (b.type !== 'github') {
      const now = b.type === 'server' ? new Map((await server.list()).map((f) => [f.path, f.text])) : null;
      for (const f of all.filter((x) => !x.isNew)) if ((now ? now.get(f.path) : await readFromFolder(b.dir, f.path)) !== f.savedText) throw new Error(`${f.path}이 다른 곳에서 바뀌었습니다. 화면을 새로 고친 뒤 다시 합치세요`);
    }
    edit((d) => {
      d.sites = [...(d.sites || []), ...others.flatMap((f) => structuredClone(f.doc.sites || []))];
      d.agents = [...(d.agents || []), ...others.flatMap((f) => structuredClone(f.doc.agents || []))];
    }, target.path);
    merged = true;
    if (b.type === 'github') {
      const list = [target, ...old.map((f) => ({ path: f.path, remove: true }))];
      const r = await commitFiles(b.conn, b.shas, list, `에디터에서 차량 파일 합치기: ${target.path}\n\n합치고 지운 파일:\n${old.map((f) => f.path).join('\n')}`);
      if (r.conflicts) throw new Error(`다른 곳에서 먼저 바뀐 파일이 있습니다: ${r.conflicts.join(', ')}. ‘GitHub’ 메뉴의 ‘최신 불러오기’로 받은 뒤 다시 합치세요`);
      written = true;
      const shas = { ...b.shas, ...r.shas };
      for (const f of old) delete shas[f.path];
      fresh = { shas, lastCommit: r.url };
    } else {
      // 합친 파일을 먼저 쓴 다음에만 지운다
      if (b.type === 'server') await server.save(target.path, target.text);
      else await saveToFolder(b.dir, target.path, target.text);
      written = true;
      for (const f of old) {
        if (b.type === 'server') await server.remove(f.path, f.savedText);
        else await removeFromFolder(b.dir, f.path);
      }
    }
    target.history = []; // 되돌리면 지운 파일의 차량이 사라지므로 합치기 전으로는 되돌리지 않는다
    target.future = [];
    markSaved(target.path);
    for (const f of others) closeFile(f.path);
    notify(`차량 파일을 ${target.path} 하나로 합쳐 저장했습니다. 지운 파일: ${old.map((f) => f.path).join(', ') || '없음'}`, 'ok');
    return true;
  } catch (e) {
    if (written) {
      markSaved(target.path);
      notify(`합친 내용은 ${target.path}에 저장했지만 나머지 파일을 지우지 못했습니다. ${others.map((f) => f.path).join(', ')}을 직접 지우고 화면을 새로 고치세요 (${e.message})`, 'error');
    } else {
      if (merged) undoIn(target.path);
      notify(`합치지 않았습니다. ${e.message}`, 'error');
    }
    return false;
  } finally {
    setBackend({ ...state.backend, ...fresh, busy: false });
  }
}
