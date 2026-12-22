// 저장: 로컬 서버면 저장소 폴더에, 폴더를 열었으면 그 폴더에, 아니면 내려받기
import { state, isDirty, markSaved, notify } from './store.js';
import { server, saveToFolder, download } from './backend.js';

export async function save(f, { quiet = false } = {}) {
  const b = state.backend || { type: 'bundled' };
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
  let ok = 0;
  for (const f of list) if (await save(f, { quiet: true })) ok++;
  const b = state.backend || { type: 'bundled' };
  if (ok) notify(b.type === 'bundled' ? `파일 ${ok}개를 내려받았습니다. 저장소의 같은 경로에 넣으세요: ${list.map((f) => f.path).join(', ')}` : `파일 ${ok}개 저장함: ${list.map((f) => f.path).join(', ')}`, 'ok');
}
