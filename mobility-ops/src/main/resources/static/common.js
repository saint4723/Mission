// 로그인해서 쓰는 화면들이 함께 쓰는 것: 서버에 보내기, 글자 모양, 위쪽 메뉴, 계정. 서버에서 온 글자는 textContent로만 넣는다.
export const $ = (id) => document.getElementById(id);
export const STATE = {
  CREATED: '접수', PLANNED: '계획됨', RUNNING: '실행 중', SUSPENDED: '보류', REPLANNING: '재계획 중', COMPLETED: '완료', FAILED: '실패', CANCELLED: '취소',
};
export const TRIP = { PLANNED: '예정', RUNNING: '운행 중', COMPLETED: '완료', INTERRUPTED: '중단', CANCELLED: '결행' };
export const RESULT = { DELIVERED: '전달 완료', RETURNED: '반송함', FAILED: '배송 실패', NO_SHOW: '보내는 분이 나오지 않음', RECOVERED: '현장에서 회수함' };
export const RESULT_STATE = { DELIVERED: 'COMPLETED', RETURNED: 'HELD', FAILED: 'FAILED', NO_SHOW: 'HELD', RECOVERED: 'FAILED', ALIGHTED: 'HELD' };
export const TEMPERATURE = { ambient: '상온', chilled: '냉장', frozen: '냉동' };
export const METHOD = { pin: '비밀번호', qr: 'QR코드' };
export const FINAL = ['COMPLETED', 'FAILED', 'CANCELLED'];
export const MODE = { IDLE: '대기', MOVING: '이동 중', AT_STOP: '정차', HELD: '안전 정지', FAULT: '고장' };
/** 노선을 다닐 수 있는 차량의 운용 형태 */
export const FORM = { ROUTE: '고정노선', DEMAND: '수요응답형' };
/** 관제의 차량이 무엇으로 움직이는지 */
export const LINK = { REAL: '실차', VIRTUAL: '가상', DISCONNECTED: '연결 안 됨' };
const kst = (opt) => new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', ...opt });
export const hm = kst({ hour: '2-digit', minute: '2-digit' });
export const hms = kst({ hour: '2-digit', minute: '2-digit', second: '2-digit' });
export const ymd = kst({ year: 'numeric', month: 'long', day: 'numeric', weekday: 'short' });
export const t = (iso, f = hm) => (iso ? f.format(new Date(iso)) : '');
const day = kst({ month: 'numeric', day: 'numeric' });
/** 시각. now와 다른 날이면 날짜도 붙인다 */
export const stamp = (iso, now) => (now && t(iso, day) !== t(now, day) ? t(iso, day) + ' ' : '') + t(iso);

export function el(tag, props = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) k === 'class' ? (e.className = v) : k.startsWith('on') ? e.addEventListener(k.slice(2), v) : (e[k] = v);
  e.append(...kids.filter((k) => k != null));
  return e;
}

const token = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
/** 이 화면이 보는 운행. 시뮬레이션 화면과, 주소에 view=simulation을 붙인 관제 화면은 따로 도는 시험 운행(/api/trial)을 본다 */
const viewing = document.body.dataset.views !== undefined && new URLSearchParams(location.search).get('view') === 'simulation';
export const WORLD = document.documentElement.dataset.world ?? (viewing ? '/api/trial' : '/api');
export const send = (path, body = {}, base = '/api') => fetch(base + path, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token() }, body: JSON.stringify(body) });
/** 서비스의 종류. 관제 화면은 이 순서로 나누어 본다 */
export const SERVICE = { 'pbv-route': '노선', drt: '호출형 PBV', 'robot-delivery': '배송로봇', 'pbv-delivery': 'PBV 화물', 'relay-delivery': '연계 배송' };

const last = {};
/** 내용이 같으면 다시 그리지 않는다. 그래야 단추를 누르는 중에 바뀌지 않는다. */
export function paint(id, data, build) {
  const key = JSON.stringify(data);
  if (last[id] === key) return;
  last[id] = key;
  $(id).replaceChildren(...[build()].flat().filter((x) => x != null));
}

/** 보내고, 거절된 이유는 errorId 자리에 보여 준다. */
export async function call(path, body, errorId) {
  const r = await send(path, body).catch(() => null);
  const err = !r ? '서버와 연결할 수 없습니다' : r.ok ? '' : (await r.json().catch(() => ({}))).error || `요청 실패 (${r.status})`;
  $(errorId).textContent = err;
  return !err;
}

// ---------- 위쪽 메뉴 ----------
const PAGES = [['/', '첫 화면'], ['/ops.html', '서비스 관제'], ['/vehicles.html', '차량·로봇'], ['/simulation.html', '시뮬레이션']];
const ROLE = { VIEWER: '보기만', OPERATOR: '운영자', ADMIN: '관리자' };
/** 로그인한 사람. openPage가 채운다 */
export const me = {};

/** 메뉴와 계정 창을 넣고 로그인한 사람을 확인한다. 로그인하지 않았으면 로그인 화면으로 간다. */
export async function openPage() {
  const s = await (await fetch('/api/session')).json();
  if (!s.username) {
    location.replace('/login.html');
    return new Promise(() => {}); // 화면이 넘어갈 때까지 더 그리지 않는다
  }
  Object.assign(me, s);
  document.body.classList.add(me.role);
  const at = location.pathname === '/index.html' ? '/' : location.pathname;
  const header = document.querySelector('header');
  header.prepend(el('nav', {}, ...PAGES.map(([href, name]) => {
    const a = el('a', { href, textContent: name });
    if (href === at) a.setAttribute('aria-current', 'page');
    return a;
  })));
  header.append(el('span', { class: 'me' }, el('span', { class: 'soft', textContent: `${me.username} (${ROLE[me.role]})` }),
    el('button', { class: 'admin', type: 'button', textContent: '계정 관리', onclick: openAccounts }),
    el('button', { type: 'button', textContent: '비밀번호 바꾸기', onclick: () => askPassword(null) }),
    el('button', { type: 'button', textContent: '로그아웃', onclick: logout })));
  document.body.insertAdjacentHTML('beforeend', DIALOGS);
  wireAccounts();
}

async function logout() {
  await send('/logout').catch(() => null);
  location.replace('/login.html');
}

// ---------- 계정 ----------
const DIALOGS = `
<dialog id="accountBox">
  <h2>계정 관리</h2>
  <table><thead><tr><th>아이디</th><th>권한</th><th></th></tr></thead><tbody id="accountRows"></tbody></table>
  <form id="newAccount" class="request">
    <h2>새 계정</h2>
    <label>아이디 <input id="newName" autocomplete="off" required></label>
    <label>처음 비밀번호 <input id="newPassword" type="password" autocomplete="new-password" minlength="10" required></label>
    <label>권한 <select id="newRole"></select></label>
    <div id="accountError" class="ALERT" role="alert"></div>
    <div class="actions"><button type="submit">만들기</button><button id="accountClose" type="button">닫기</button></div>
  </form>
</dialog>
<dialog id="passwordBox">
  <form id="passwordForm" class="request">
    <h2 id="passwordTitle">비밀번호 바꾸기</h2>
    <label id="currentRow">지금 비밀번호 <input id="current" type="password" autocomplete="current-password"></label>
    <label>새 비밀번호 <input id="next" type="password" autocomplete="new-password" minlength="10" required></label>
    <div class="soft">10자 이상. 바꾸면 이 계정으로 로그인한 곳이 모두 로그아웃됩니다.</div>
    <div id="passwordError" class="ALERT" role="alert"></div>
    <div class="actions"><button type="submit">바꾸기</button><button id="passwordClose" type="button">닫기</button></div>
  </form>
</dialog>`;
let target = null; // 관리자가 비밀번호를 새로 정해 줄 계정. 내 비밀번호이면 null

async function showAccounts() {
  const list = await (await fetch('/api/accounts')).json();
  $('accountRows').replaceChildren(...list.map((a) => {
    const path = `/accounts/${encodeURIComponent(a.username)}`;
    const role = el('select', { onchange: async () => { await call(path, { role: role.value }, 'accountError'); if (a.username === me.username) location.reload(); else showAccounts(); } },
      ...Object.entries(ROLE).map(([k, v]) => el('option', { value: k, textContent: v })));
    role.value = a.role;
    role.setAttribute('aria-label', `${a.username} 권한`);
    return el('tr', {}, el('td', { textContent: a.username }), el('td', {}, role), el('td', {}, el('div', { class: 'actions' },
      el('button', { type: 'button', textContent: '비밀번호 정하기', onclick: () => askPassword(a.username) }),
      a.username === me.username ? null : el('button', { type: 'button', textContent: '삭제', onclick: async () => confirm(`'${a.username}' 계정을 지울까요?`) && (await call(path + '/delete', {}, 'accountError')) && showAccounts() }))));
  }));
}

function askPassword(username) {
  target = username && username !== me.username ? username : null;
  $('passwordTitle').textContent = target ? `${target}의 비밀번호 정하기` : '비밀번호 바꾸기';
  $('currentRow').hidden = !!target;
  $('current').required = !target;
  $('passwordForm').reset();
  $('passwordError').textContent = '';
  $('passwordBox').showModal();
}

function openAccounts() {
  $('accountError').textContent = '';
  showAccounts();
  $('accountBox').showModal();
}

function wireAccounts() {
  $('newRole').append(...Object.entries(ROLE).map(([k, v]) => el('option', { value: k, textContent: v })));
  $('newRole').value = 'OPERATOR';
  $('accountClose').onclick = () => $('accountBox').close();
  $('newAccount').onsubmit = async (e) => {
    e.preventDefault();
    if (!(await call('/accounts', { username: $('newName').value.trim(), password: $('newPassword').value, role: $('newRole').value }, 'accountError'))) return;
    $('newName').value = $('newPassword').value = '';
    showAccounts();
  };
  $('passwordClose').onclick = () => $('passwordBox').close();
  $('passwordForm').onsubmit = async (e) => {
    e.preventDefault();
    const next = $('next').value;
    const ok = target ? await call(`/accounts/${encodeURIComponent(target)}`, { password: next }, 'passwordError') : await call('/password', { current: $('current').value, next }, 'passwordError');
    if (!ok) return;
    if (!target) return location.replace('/login.html');
    $('passwordBox').close();
  };
}
