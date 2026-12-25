// 가맹점 화면. 주소의 # 뒤에 있는 열쇠로 자기 가게의 주문만 본다. 주문을 받거나 거절하고, 로봇에 실을 때 쓸 비밀번호를 본다.
const $ = (id) => document.getElementById(id);
const time = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', hour: '2-digit', minute: '2-digit' });
const hm = (iso) => time.format(new Date(iso));
const api = () => '/api/store/' + encodeURIComponent(location.hash.slice(1));
let timer, shown = '', ad;

function el(tag, props = {}, ...kids) {
  const e = document.createElement(tag);
  Object.assign(e, props);
  e.append(...kids.filter((k) => k !== null));
  return e;
}

async function send(action, body, button) {
  const csrf = decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
  button.disabled = true;
  try {
    const r = await fetch(`${api()}/${action}`, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrf }, body: JSON.stringify(body) });
    $('error').textContent = r.ok ? '' : (await r.json().catch(() => ({}))).error || `처리하지 못했습니다 (${r.status})`;
  } catch {
    $('error').textContent = '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.';
  }
  button.disabled = false;
  await load();
}

function card(o) {
  const ref = { missionId: o.missionId, no: o.no };
  const kids = [el('b', { textContent: `${o.title}, ${hm(o.askedAt)} 주문` }), el('div', { className: 'items', textContent: o.items })];
  if (o.note) return el('section', { className: 'card soft' }, ...kids, el('div', { textContent: o.note }));
  if (o.state === 'REQUESTED') {
    const cook = el('input', { type: 'number', min: 0, max: 180, value: o.cookMin, required: true });
    const reason = el('select', {}, ...['재료 소진', '영업 종료', '주문이 밀림', '가게 사정'].map((x) => el('option', { textContent: x })));
    const yes = el('button', { type: 'button', className: 'primary', textContent: '주문 받기' }), no = el('button', { type: 'button', textContent: '받지 않기' });
    yes.onclick = () => cook.reportValidity() && send('accept', { ...ref, cookMin: Number(cook.value) }, yes);
    no.onclick = () => confirm(`이 주문을 받지 않을까요? 고객에게 '${reason.value}'(으)로 알립니다.`) && send('reject', { ...ref, reason: reason.value }, no);
    kids.push(el('div', { className: 'actions' }, el('label', {}, '조리 시간(분) ', cook), yes), el('div', { className: 'actions' }, el('label', {}, '까닭 ', reason), no));
  } else {
    if (o.returning) kids.push(el('div', { className: 'WARN', textContent: '전달하지 못한 물품이 돌아옵니다. 로봇에서 꺼내 주세요.' }));
    else kids.push(el('div', { textContent: `${hm(o.readyAt)}까지 준비해 주세요. ${o.robot ? `${o.robot}가 싣습니다.` : '로봇은 준비가 끝날 때에 맞추어 갑니다.'}` }));
    if (o.code) kids.push(el('div', {}, '로봇에 넣을 비밀번호 ', el('span', { className: 'code', textContent: o.code })));
    if (o.canDeclare) {
      const done = el('button', { type: 'button', className: 'primary', textContent: o.returning ? '다 꺼냈습니다' : '다 실었습니다' });
      done.onclick = () => send('declare', ref, done);
      kids.push(el('div', { className: 'actions' }, done));
    }
  }
  return el('section', { className: 'card' }, ...kids);
}

async function load() {
  let r;
  try {
    r = location.hash.length > 1 ? await fetch(api()) : { status: 404 };
  } catch {
    $('net').textContent = '연결이 끊겼습니다. 다시 연결하는 중입니다.';
    return;
  }
  $('net').textContent = '';
  if (r.status === 404) {
    $('status').textContent = '가게를 찾을 수 없습니다. 받은 주소를 다시 확인해 주세요.';
    $('orders').replaceChildren();
    $('adForm').hidden = true;
    clearInterval(timer);
    return;
  }
  if (!r.ok) return void ($('net').textContent = '잠시 후 다시 시도합니다.');
  const s = await r.json(), wait = s.orders.filter((o) => o.state === 'REQUESTED').length;
  $('status').textContent = wait ? `${s.name}: 새 주문 ${wait}건` : `${s.name}: 새 주문 없음`;
  document.title = (wait ? `(${wait}) ` : '') + s.name;
  $('adForm').hidden = false;
  if (ad !== (s.ad ?? '')) { // 적는 사이에 칸이 바뀌지 않게
    ad = s.ad ?? '';
    $('ad').value = ad;
    $('adNow').textContent = ad ? `지금 보이는 소개: ${ad}` : '지금 올린 소개가 없습니다.';
    $('adOff').hidden = !ad;
  }
  const now = JSON.stringify(s.orders);
  if (now === shown) return; // 조리 시간을 적는 사이에 칸이 바뀌지 않게
  shown = now;
  $('orders').replaceChildren(...s.orders.map(card));
}

$('adForm').onsubmit = (e) => {
  e.preventDefault();
  send('ad', { text: $('ad').value }, e.submitter ?? $('adForm').querySelector('button'));
};
$('adOff').onclick = () => send('ad', { text: '' }, $('adOff'));
timer = setInterval(load, 3000);
addEventListener('hashchange', () => location.reload());
load();
