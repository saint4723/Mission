// GitHub 저장소에 바로 읽고 쓰기. 서버 없이 브라우저가 GitHub REST API를 직접 부른다.
// 인증은 사용자가 만든 개인 액세스 토큰(fine-grained, 이 저장소의 Contents 읽기·쓰기)으로 한다.
// 토큰은 페이지에 들어 있지 않고, 사용자가 입력하면 이 브라우저에만 보관한다.
import { FOLDERS } from './kinds.js';

const API = 'https://api.github.com';
const KEY = 'mission-editor.github';
export const DEFAULT_REPO = 'saint4723/Mission';
export const DEFAULT_BRANCH = 'main';

// 기억해 둔 연결 정보: { repo, branch, token, remember }
export function loadConn() {
  try {
    return JSON.parse(localStorage.getItem(KEY) || sessionStorage.getItem(KEY) || 'null');
  } catch {
    return null;
  }
}
export function storeConn(c) {
  localStorage.removeItem(KEY);
  sessionStorage.removeItem(KEY);
  if (c) (c.remember ? localStorage : sessionStorage).setItem(KEY, JSON.stringify(c));
}

export class GitHubError extends Error {
  constructor(status, msg) {
    super(msg);
    this.status = status;
  }
}

function client({ repo, token }) {
  const call = async (method, path, body) => {
    let r;
    try {
      r = await fetch(`${API}/repos/${repo}${path}`, {
        method,
        headers: { Accept: 'application/vnd.github+json', Authorization: `Bearer ${token}`, 'X-GitHub-Api-Version': '2022-11-28', ...(body ? { 'Content-Type': 'application/json' } : {}) },
        body: body ? JSON.stringify(body) : undefined,
        cache: 'no-store',
      });
    } catch (e) {
      throw new GitHubError(0, `GitHub에 연결하지 못했습니다 (${e.message})`);
    }
    const data = await r.json().catch(() => ({}));
    if (!r.ok) throw new GitHubError(r.status, explain(r.status, data.message));
    return data;
  };
  return call;
}

function explain(status, msg = '') {
  if (status === 401) return '토큰이 맞지 않거나 만료됐습니다. 토큰을 다시 넣어 주세요.';
  if (status === 403) return `이 토큰으로는 할 수 없습니다. 토큰에 이 저장소의 Contents 읽기·쓰기 권한이 있는지 확인하세요. (${msg})`;
  if (status === 404) return '저장소나 브랜치를 찾지 못했습니다. 이름과 토큰의 저장소 범위를 확인하세요.';
  return `GitHub 오류 ${status}: ${msg}`;
}

const utf8 = (b64) => new TextDecoder().decode(Uint8Array.from(atob(b64.replace(/\n/g, '')), (c) => c.charCodeAt(0)));

const wanted = (p) => {
  const [dir, name, more] = p.split('/');
  return !more && FOLDERS.includes(dir) && /\.ya?ml$/.test(name || '');
};

// 브랜치 최신 커밋의 설정 파일과 스키마를 읽는다.
// 돌려주는 shas는 파일별 blob sha로, 저장할 때 다른 곳에서 먼저 바뀌었는지 비교하는 데 쓴다.
export async function loadRepo(conn) {
  const call = client(conn);
  const ref = await call('GET', `/git/ref/heads/${encodeURIComponent(conn.branch)}`);
  const head = ref.object.sha;
  const tree = await call('GET', `/git/trees/${head}?recursive=1`);
  const blobs = tree.tree.filter((e) => e.type === 'blob' && (wanted(e.path) || /^spec\/schema\/[^/]+\.schema\.json$/.test(e.path)));
  const texts = await pool(blobs, 8, async (e) => utf8((await call('GET', `/git/blobs/${e.sha}`)).content));
  const files = [];
  const shas = {};
  let schemas = null;
  blobs.forEach((e, i) => {
    if (e.path.startsWith('spec/')) (schemas ||= {})[e.path.split('/').pop()] = JSON.parse(texts[i]);
    else {
      files.push({ path: e.path, text: texts[i] });
      shas[e.path] = e.sha;
    }
  });
  return { head, files, shas, schemas };
}

// 여러 파일을 커밋 하나로 브랜치에 올린다.
// 읽은 뒤에 다른 PC 등에서 같은 파일이 바뀌었으면 올리지 않고 conflicts로 알려 준다.
export async function commitFiles(conn, known, list, message) {
  const call = client(conn);
  for (let attempt = 0; attempt < 3; attempt++) {
    const ref = await call('GET', `/git/ref/heads/${encodeURIComponent(conn.branch)}`);
    const head = ref.object.sha;
    const commit = await call('GET', `/git/commits/${head}`);
    const tree = await call('GET', `/git/trees/${commit.tree.sha}?recursive=1`);
    const now = Object.fromEntries(tree.tree.filter((e) => e.type === 'blob').map((e) => [e.path, e.sha]));
    const conflicts = list.filter((f) => (now[f.path] || null) !== (known[f.path] || null)).map((f) => f.path);
    if (conflicts.length) return { conflicts, remote: Object.fromEntries(conflicts.map((p) => [p, now[p] || null])) };
    const newTree = await call('POST', '/git/trees', { base_tree: commit.tree.sha, tree: list.map((f) => ({ path: f.path, mode: '100644', type: 'blob', content: f.text })) });
    const made = await call('POST', '/git/commits', { message, tree: newTree.sha, parents: [head] });
    try {
      await call('PATCH', `/git/refs/heads/${encodeURIComponent(conn.branch)}`, { sha: made.sha, force: false });
    } catch (e) {
      if (e.status === 422) continue; // 그 사이 브랜치가 움직였다: 다시 비교한다
      throw e;
    }
    const after = await call('GET', `/git/trees/${newTree.sha}?recursive=1`);
    const shas = {};
    for (const e of after.tree) if (list.some((f) => f.path === e.path)) shas[e.path] = e.sha;
    return { commit: made.sha, url: made.html_url, shas };
  }
  throw new GitHubError(409, '브랜치가 계속 바뀌고 있어 저장하지 못했습니다. 잠시 뒤 다시 저장하세요.');
}

async function pool(items, n, fn) {
  const out = new Array(items.length);
  let i = 0;
  await Promise.all(
    Array.from({ length: Math.min(n, items.length) }, async () => {
      while (i < items.length) {
        const k = i++;
        out[k] = await fn(items[k]);
      }
    }),
  );
  return out;
}
