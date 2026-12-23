// 위쪽 줄 맨 앞의 ‘저장 폴더’ 버튼. 어느 방식으로 열었든 생성한 YAML을 어디에 저장하는지 보여 주고 바꾼다.
import { useState } from 'preact/hooks';
import { state, isDirty, setBackend, setSchemas, loadFiles, notify } from './store.js';
import { server, canUseFolder } from './backend.js';
import { pickSaveDir } from './savedir.js';

export function SaveDirButton({ onGitHub }) {
  const b = state.backend || { type: 'bundled' };
  const [open, setOpen] = useState(false);
  let label;
  let title;
  if (b.type === 'server') (label = b.repo), (title = '로컬 서버가 YAML을 읽고 저장하는 폴더입니다. 눌러서 바꿉니다.');
  else if (b.type === 'github') (label = `GitHub ${b.conn.repo} · ${b.conn.branch}`), (title = 'GitHub 저장소에 커밋으로 저장합니다');
  else if (b.type === 'folder') (label = b.name), (title = '연 폴더에 저장합니다');
  else if (canUseFolder()) (label = b.saveDir || '고르지 않음'), (title = '저장할 때 파일을 넣을 내 컴퓨터의 저장소 폴더(예: C:\\Work\\Mission)');
  else (label = '내려받기 폴더'), (title = '이 브라우저는 폴더를 고를 수 없어 내려받기로 저장합니다. Chrome·Edge를 쓰면 폴더를 고를 수 있습니다.');
  const click = async () => {
    if (b.type === 'server') return setOpen(true);
    if (b.type === 'github') return onGitHub();
    if (b.type === 'bundled' && canUseFolder()) {
      try {
        const d = await pickSaveDir();
        setBackend({ ...state.backend, saveDir: d.name });
        notify(`이제 저장하면 ${d.name} 폴더의 services/, routes/ 등 제 경로에 들어갑니다`, 'ok');
      } catch (e) {
        if (e.name !== 'AbortError') notify(`폴더를 고르지 못했습니다: ${e.message}`, 'error');
      }
      return;
    }
    notify(title, 'info');
  };
  return (
    <>
      <button class="savedir" onClick={click} title={title}>
        <span class="muted small">저장 폴더</span> <b>{label}</b>
      </button>
      {open && <ServerDirDialog onClose={() => setOpen(false)} />}
    </>
  );
}

function ServerDirDialog({ onClose }) {
  const b = state.backend;
  const [path, setPath] = useState(b.repo || '');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const apply = async (p) => {
    if (state.files.some(isDirty) && !confirm('저장하지 않은 내용이 있습니다. 폴더를 바꾸면 그 폴더의 파일로 목록을 바꿉니다. 계속할까요?')) return;
    setBusy(true);
    setError(null);
    try {
      const caps = await server.switchRepo(p);
      setSchemas(await server.schemas());
      setBackend({ ...state.backend, ...caps });
      const files = await server.list();
      loadFiles(files, { replace: true });
      notify(`저장 폴더: ${caps.repo} (파일 ${files.length}개)${caps.isRepo ? '' : ' · 저장소가 아닌 폴더라 스키마·템플릿은 기본 저장소 것을 씁니다'}`, 'ok');
      onClose();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };
  const browse = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await server.browse();
      if (r.path) setPath(r.path);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <div class="modal-bg" onClick={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <div class="modal" role="dialog" aria-label="저장 폴더">
        <h3>YAML 저장 폴더</h3>
        <p class="small">
          에디터가 파일을 읽고 저장하는 폴더입니다. 저장소 폴더(예: <code>C:\Work\Mission</code>)를 고르면 서비스는 <code>services\</code>, 노선은 <code>routes\</code>처럼 제 위치에 저장됩니다. 고른 폴더는 서버를 다시 켜도 기억합니다.
        </p>
        <label class="field">
          <span>폴더 경로</span>
          <span class="btn-row">
            <input class="grow" value={path} onInput={(e) => setPath(e.target.value)} placeholder="C:\Work\Mission" />
            {b.canBrowse && (
              <button disabled={busy} onClick={browse}>
                찾아보기…
              </button>
            )}
          </span>
        </label>
        {b.canBrowse && <p class="muted small">‘찾아보기’를 누르면 이 컴퓨터에 폴더 선택 창이 뜹니다. 안 보이면 작업 표시줄에서 Java 창을 찾아 보세요.</p>}
        {b.defaultRepo && b.defaultRepo !== b.repo && (
          <p class="muted small">
            기본 저장소: <code>{b.defaultRepo}</code>{' '}
            <button class="small" disabled={busy} onClick={() => apply('')}>
              기본으로 되돌리기
            </button>
          </p>
        )}
        {error && <div class="err">{error}</div>}
        <div class="btn-row">
          <button class="accent" disabled={busy || !path.trim()} onClick={() => apply(path)}>
            {busy ? '처리 중…' : '이 폴더 사용'}
          </button>
          <span class="grow" />
          <button disabled={busy} onClick={onClose}>
            닫기
          </button>
        </div>
      </div>
    </div>
  );
}
