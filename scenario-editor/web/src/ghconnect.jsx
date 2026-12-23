// GitHub 연결 창과 연결·최신 불러오기 동작
import { useState } from 'preact/hooks';
import { state, isDirty, loadFiles, setSchemas, setBackend, notify } from './store.js';
import { loadRepo, loadConn, storeConn, DEFAULT_REPO, DEFAULT_BRANCH } from './github.js';

const TOKEN_URL = 'https://github.com/settings/personal-access-tokens/new';

// 저장소를 읽어 작업 공간을 GitHub 파일로 바꾼다
export async function connectGitHub(conn, { quiet = false } = {}) {
  const r = await loadRepo(conn);
  if (r.schemas) setSchemas(r.schemas);
  setBackend({ type: 'github', conn, shas: r.shas, head: r.head });
  loadFiles(r.files, { replace: true });
  if (!quiet) notify(`GitHub ${conn.repo} · ${conn.branch}에서 파일 ${r.files.length}개를 불러왔습니다`, 'ok');
}

// 다른 PC에서 올린 내용을 받는다. 이 화면에서 고치고 저장하지 않은 파일은 그대로 둔다.
export async function pullGitHub() {
  const b = state.backend;
  const r = await loadRepo(b.conn);
  const dirty = new Set(state.files.filter(isDirty).map((f) => f.path));
  if (r.schemas) setSchemas(r.schemas);
  const shas = { ...r.shas };
  for (const p of dirty) shas[p] = b.shas[p]; // 고친 파일은 읽었던 판을 기준으로 남겨, 저장할 때 바뀐 것을 알린다
  const keep = state.files.filter((f) => dirty.has(f.path));
  setBackend({ ...b, shas, head: r.head });
  loadFiles(r.files.filter((f) => !dirty.has(f.path)), { replace: true });
  if (keep.length) (state.files.push(...keep), state.files.sort((a, c) => a.path.localeCompare(c.path)), loadFiles([]));
  const changed = keep.filter((f) => (r.shas[f.path] || null) !== (b.shas[f.path] || null)).map((f) => f.path);
  notify(
    changed.length
      ? `최신 파일을 받았습니다. 내가 고치고 있는 ${changed.join(', ')}은 다른 곳에서도 바뀌어 그대로 두었습니다. 저장하면 덮어쓸지 묻습니다.`
      : `최신 파일 ${r.files.length}개를 받았습니다${keep.length ? ` (저장하지 않은 ${keep.length}개는 그대로 둠)` : ''}`,
    changed.length ? 'info' : 'ok',
  );
}

export function disconnectGitHub() {
  storeConn(null);
  notify('GitHub 연결을 끊고 이 브라우저에서 토큰을 지웠습니다. 열린 파일은 그대로 있고, 저장은 내려받기로 합니다.', 'info');
  setBackend({ type: 'bundled' });
}

export function GitHubDialog({ onClose }) {
  const b = state.backend || {};
  const saved = loadConn() || {};
  const [repo, setRepo] = useState(saved.repo || DEFAULT_REPO);
  const [branch, setBranch] = useState(saved.branch || DEFAULT_BRANCH);
  const [token, setToken] = useState('');
  const [remember, setRemember] = useState(saved.remember ?? true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const connected = b.type === 'github';

  const run = async (fn) => {
    setBusy(true);
    setError(null);
    try {
      await fn();
      onClose();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };
  const connect = () =>
    run(async () => {
      if (state.files.some(isDirty) && !confirm('저장하지 않은 내용이 있습니다. GitHub 파일을 불러오면 지금 목록을 바꿉니다. 계속할까요?')) throw new Error('취소했습니다');
      const conn = { repo: repo.trim(), branch: branch.trim() || DEFAULT_BRANCH, token: token.trim() || saved.token, remember };
      if (!conn.token) throw new Error('토큰을 넣어 주세요');
      await connectGitHub(conn);
      storeConn(conn);
    });

  return (
    <div class="modal-bg" onClick={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <div class="modal" role="dialog" aria-label="GitHub 연결">
        <h3>GitHub에 바로 저장</h3>
        {connected ? (
          <>
            <p>
              <b>{b.conn.repo}</b>의 <b>{b.conn.branch}</b> 브랜치에 연결돼 있습니다. ‘저장’을 누르면 고친 파일이 커밋 하나로 올라갑니다.
            </p>
            <p class="muted small">다른 PC에서 작업을 시작할 때는 ‘최신 불러오기’로 받으세요. 같은 파일을 다른 곳에서 먼저 고쳤으면 저장할 때 덮어쓸지 묻습니다.</p>
            {b.lastCommit && (
              <p class="small">
                마지막 저장:{' '}
                <a href={b.lastCommit} target="_blank" rel="noopener">
                  커밋 보기
                </a>
              </p>
            )}
            {error && <div class="err">{error}</div>}
            <div class="btn-row">
              <button class="accent" disabled={busy} onClick={() => run(pullGitHub)}>
                {busy ? '불러오는 중…' : '최신 불러오기'}
              </button>
              <button disabled={busy} onClick={() => (disconnectGitHub(), onClose())}>
                연결 끊기
              </button>
              <span class="grow" />
              <button disabled={busy} onClick={onClose}>
                닫기
              </button>
            </div>
          </>
        ) : (
          <>
            <p class="small">어느 PC에서든 이 페이지만 열면 저장소의 최신 파일을 불러와 고치고, 저장하면 GitHub에 바로 커밋합니다. PC(브라우저)마다 처음 한 번 토큰을 넣으면 됩니다.</p>
            <details class="small">
              <summary>토큰 만드는 법</summary>
              <ol>
                <li>
                  <a href={TOKEN_URL} target="_blank" rel="noopener">
                    GitHub 토큰 만들기 화면
                  </a>
                  을 엽니다 (Fine-grained token).
                </li>
                <li>Repository access에서 ‘Only select repositories’를 고르고 {repo || DEFAULT_REPO}를 고릅니다.</li>
                <li>Permissions의 Contents를 ‘Read and write’로 바꾸고 만듭니다. 기간은 원하는 만큼 정하세요.</li>
                <li>
                  나온 토큰(<code>github_pat_…</code>)을 아래에 붙여 넣습니다.
                </li>
              </ol>
            </details>
            <label class="field">
              <span>저장소</span>
              <input value={repo} onInput={(e) => setRepo(e.target.value)} placeholder="owner/repo" />
            </label>
            <label class="field">
              <span>브랜치</span>
              <input value={branch} onInput={(e) => setBranch(e.target.value)} />
            </label>
            <label class="field">
              <span>토큰</span>
              <input type="password" value={token} onInput={(e) => setToken(e.target.value)} placeholder={saved.token ? '기억한 토큰 사용 (바꾸려면 새로 입력)' : 'github_pat_…'} autocomplete="off" />
            </label>
            <label class="small check">
              <input type="checkbox" checked={remember} onChange={(e) => setRemember(e.target.checked)} /> 이 브라우저에 기억 (끄면 탭을 닫을 때 지움)
            </label>
            <p class="muted small">토큰은 이 브라우저에만 보관되고 GitHub 말고 다른 곳으로 보내지 않습니다. 공용 PC에서는 ‘기억’을 끄세요.</p>
            {error && <div class="err">{error}</div>}
            <div class="btn-row">
              <button class="accent" disabled={busy || !repo.trim()} onClick={connect}>
                {busy ? '불러오는 중…' : '연결하고 불러오기'}
              </button>
              <span class="grow" />
              <button disabled={busy} onClick={onClose}>
                닫기
              </button>
            </div>
          </>
        )}
      </div>
    </div>
  );
}
