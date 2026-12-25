// 고객 화면. 주소의 # 뒤에 있는 열쇠로 자기 요청 하나만 본다. # 뒤는 서버 기록이나 다른 사이트에 남지 않는다.
import { recommend, drawPoints, pointButtons } from './points.js';

const $ = (id) => document.getElementById(id);
const time = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', hour: '2-digit', minute: '2-digit' });
const hm = (iso) => time.format(new Date(iso));
let map, pins = {}, timer, picking = null;

function pin(key, at, text, kind) {
  if (!at) {
    pins[key]?.remove();
    delete pins[key];
    return;
  }
  const tag = document.createElement('span');
  tag.className = kind;
  tag.textContent = text;
  pins[key] = pins[key]?.setLatLng(at) ?? L.marker(at, { icon: L.divIcon({ html: tag, className: '', iconSize: [0, 0] }), interactive: false, keyboard: false }).addTo(map);
}

function draw(t) {
  $('map').hidden = t.done;
  if (t.done) return;
  if (!map) {
    map = L.map('map').fitBounds(L.latLngBounds([t.pickup, t.destination, ...(t.vehicleAt ? [t.vehicleAt] : [])]).pad(0.3));
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
    map.on('click', (e) => picked(e.latlng));
  }
  pin('pickup', t.pickup, t.call ? '탑승지' : '보내는 곳', 'pin');
  pin('destination', t.destination, t.call ? '하차지' : '받는 곳', 'pin go');
  pin('vehicle', t.vehicleAt, t.vehicle, 'veh MOVING');
}

/** 차량에 넣거나 비출 코드. 문이 열리면 다 옮겼다고 알리는 단추가 나온다 */
let shown = '';
function drawCodes(codes) {
  const now = JSON.stringify(codes);
  if (now === shown) return; // 누르는 사이에 단추가 바뀌지 않게
  shown = now;
  $('codes').replaceChildren(...codes.map((c) => {
    const li = document.createElement('li'), title = document.createElement('b');
    title.textContent = c.title;
    li.append(title);
    if (c.qr) {
      const qr = qrcode(0, 'M');
      qr.addData(c.code);
      qr.make();
      const img = document.createElement('img');
      img.src = qr.createDataURL(6);
      img.alt = `${c.title} 차량에 비출 QR코드`;
      li.append(img);
    } else if (c.code) {
      const code = document.createElement('span');
      code.className = 'code';
      code.textContent = c.code;
      li.append(code);
    }
    if (c.waitUntil) {
      const wait = document.createElement('span');
      wait.textContent = `${hm(c.waitUntil)}까지 기다립니다`;
      li.append(wait);
    }
    if (c.canOpen) {
      const open = document.createElement('button');
      open.type = 'button';
      open.textContent = '문 열기';
      open.onclick = () => send('open', { contact: c.key }, open);
      li.append(open);
    }
    if (c.canCome) {
      const come = document.createElement('button');
      come.type = 'button';
      come.textContent = '가고 있습니다';
      come.onclick = () => send('coming', { contact: c.key }, come);
      li.append(come);
    }
    if (c.canDeclare) {
      const done = document.createElement('button');
      done.type = 'button';
      done.textContent = c.declare;
      done.onclick = () => send('declare', { contact: c.key }, done);
      li.append(done);
    }
    return li;
  }));
}

/** 타고 있던 차량이 고장 나면 어떻게 할지 고른다 */
const CHOICE = { CONTINUE: '고칠 때까지 기다리기', REASSIGN: '다른 차량으로 갈아타기', ALIGHT: '여기서 내리기' };
let offered = '';
function drawChoices(choices) {
  if (choices.join() === offered) return;
  offered = choices.join();
  $('choices').replaceChildren(...choices.map((c) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = CHOICE[c];
    b.onclick = () => (c !== 'ALIGHT' || confirm('여기서 내리고 운행을 끝낼까요?')) && send('choose', { choice: c }, b);
    return b;
  }));
}

/** 가는 도중에 바꾼다. 단추를 누르고 지도에서 새 자리를 고른다 */
const CHANGE = { pickup: '탈 곳 바꾸기', destination: '내릴 곳 바꾸기', via: '경유지 더하기' };
const nameOf = (what) => ($('changes').dataset.call ? CHANGE[what] : what === 'destination' ? '받는 곳 바꾸기' : '보내는 곳 바꾸기');
let changeable = null;
function drawChanges(changes, call) {
  if (picking && !changes.includes(picking)) pick(null);
  if (changes.join() === changeable) return;
  changeable = changes.join();
  $('changes').dataset.call = call ? '1' : '';
  $('changes').replaceChildren(...changes.map((what) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.dataset.what = what;
    b.textContent = nameOf(what);
    b.setAttribute('aria-pressed', 'false');
    b.onclick = () => pick(picking === what ? null : what);
    return b;
  }));
}

/** 지도 대신 고를 수 있는 무인보관함. 받는 곳에서 가까운 순서로 온다 */
let lockers = '';
function drawLockers(list) {
  const now = JSON.stringify(list.map((l) => [l.id, l.name, l.free]));
  if (now === lockers) return;
  lockers = now;
  $('locker').replaceChildren(new Option('무인보관함에서 고르기', ''), ...list.map((l) => new Option(`${l.name} (빈 칸 ${l.free})`, l.id)));
}
$('locker').onchange = async () => {
  const what = picking, box = $('locker').value, name = $('locker').selectedOptions[0].textContent;
  if (!what || !box) return;
  pick(null);
  if (confirm(`${name}: ${nameOf(what)}를 여기로 할까요?`)) await send('change', { what, locker: box }, $('locker'));
};

let pointLayer = null;
function pick(what) {
  picking = what;
  pointLayer?.remove();
  $('points').hidden = true;
  $('locker').value = '';
  $('lockerRow').hidden = !what || $('locker').options.length < 2;
  for (const b of $('changes').children) b.setAttribute('aria-pressed', String(b.dataset.what === what));
  $('picking').hidden = !what;
  $('picking').textContent = what ? `${nameOf(what)}: 지도에서 새 자리를 누르세요. 그만두려면 단추를 다시 누르세요.` : '';
  $('map').classList.toggle('picking', !!what);
  if (what) $('map').scrollIntoView({ block: 'center' });
}

async function picked(at) {
  const what = picking;
  if (!what) return;
  const button = [...$('changes').children].find((b) => b.dataset.what === what);
  if ($('changes').dataset.call) return choosePoint(what, [at.lat, at.lng], button);
  pick(null);
  if (confirm(`${nameOf(what)}: 고른 자리로 할까요?`)) await send('change', { what, lat: at.lat, lon: at.lng }, button);
}

/** 고른 자리에서 걸어갈 수 있는 승차점을 추천하고, 하나를 누르면 그곳으로 바꾼다 */
async function choosePoint(what, at, button) {
  let list;
  try {
    list = await recommend(`/api/track/${encodeURIComponent(location.hash.slice(1))}/points`, at);
  } catch (x) {
    $('picking').textContent = x instanceof TypeError ? '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.' : x.message;
    return;
  }
  if (picking !== what) return; // 그사이에 그만둠
  const go = async (i) => {
    pick(null);
    await send('change', { what, lat: list[i].at[0], lon: list[i].at[1] }, button);
  };
  $('picking').textContent = `${nameOf(what)}: 차량이 설 수 있는 곳에서 고르세요. 지도를 다시 누르면 다른 곳을 찾습니다.`;
  pointLayer?.remove();
  pointLayer = L.layerGroup().addTo(map);
  drawPoints(pointLayer, list, -1, go);
  map.fitBounds(L.latLngBounds([at, ...list.map((x) => x.at)]).pad(0.4), { maxZoom: 17 });
  $('points').replaceChildren(...pointButtons(list, -1, go));
  $('points').hidden = false;
}

/** 성공하면 서버의 답, 아니면 null */
async function send(what, body, button) {
  let got = null;
  const csrf = decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
  button.disabled = true;
  try {
    const r = await fetch(`/api/track/${encodeURIComponent(location.hash.slice(1))}/${what}`, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrf }, body: JSON.stringify(body) });
    const answer = await r.json().catch(() => ({}));
    if (r.ok) got = answer;
    $('error').textContent = r.ok ? '' : answer.error || `처리하지 못했습니다 (${r.status})`;
  } catch {
    $('error').textContent = '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.';
  }
  button.disabled = false;
  await load();
  return got;
}

async function load() {
  const token = location.hash.slice(1);
  let r;
  try {
    r = token ? await fetch('/api/track/' + encodeURIComponent(token)) : { status: 404 };
  } catch {
    $('net').textContent = '연결이 끊겼습니다. 다시 연결하는 중입니다.';
    return;
  }
  $('net').textContent = '';
  if (r.status === 404) {
    $('title').textContent = '요청을 찾을 수 없습니다';
    $('status').textContent = '주소가 잘렸거나 지난 요청입니다. 받은 주소를 다시 확인해 주세요.';
    $('when').textContent = '';
    $('map').hidden = $('cancel').hidden = $('share').hidden = $('guard').hidden = true;
    drawCodes([]);
    drawChoices([]);
    drawChanges([], false);
    drawOrders({ orders: [], shops: [] });
    clearInterval(timer);
    return;
  }
  if (!r.ok) return void ($('net').textContent = '잠시 후 다시 시도합니다.');
  const t = await r.json();
  $('title').textContent = t.title;
  $('status').textContent = t.status;
  $('when').textContent = t.done ? '' : [t.eta ? `도착 예상 ${hm(t.eta)}` : '', `${t.call ? '탑승 예정' : '기한'} ${hm(t.due)}`].filter(Boolean).join(', ');
  draw(t);
  drawCodes(t.codes);
  drawChoices(t.choices);
  drawLockers(t.lockers);
  drawChanges(t.changes, t.call);
  drawOrders(t);
  $('share').hidden = !t.recipient;
  $('guard').hidden = !t.guardian;
  if (t.guardian) $('guardian').href = '/guardian.html#' + t.guardian;
  if (t.recipient) $('recipient').href = '/track.html#' + t.recipient;
  $('messages').replaceChildren(...t.messages.toReversed().map((m) => {
    const li = document.createElement('li'), at = document.createElement('time');
    at.textContent = hm(m.at);
    li.append(at, m.text);
    return li;
  }));
  $('cancel').hidden = !t.cancellable;
  $('cancel').textContent = t.riding ? '가까운 곳에서 내리기' : '요청 취소';
  $('cancel').dataset.riding = t.riding ? '1' : '';
  if (t.done) clearInterval(timer);
}

/** 가게에 낸 주문과, 더 주문할 수 있는 가게 */
const ORDER = { REQUESTED: '가게의 답을 기다림', ACCEPTED: '준비하는 중', REJECTED: '가게가 받지 못함', CANCELLED: '취소됨' };
let ordered = '', open = '';
function drawOrders({ orders, shops }) {
  const now = JSON.stringify(orders);
  if (now !== ordered) {
    ordered = now;
    $('orders').replaceChildren(...orders.map((o) => {
      const li = document.createElement('li');
      li.append(`${o.store}: ${o.items} (${o.moved ? '따로 배달' : o.loaded ? '실었음' : ORDER[o.state]}) `);
      if (o.moved) {
        const a = document.createElement('a');
        a.href = '/track.html#' + o.moved;
        a.textContent = '따로 오는 배달 보기';
        li.append(a);
      }
      if (o.cancellable) {
        const b = document.createElement('button');
        b.type = 'button';
        b.textContent = '이 주문 취소';
        b.onclick = () => send('orders/cancel', { no: o.no }, b);
        li.append(b);
      }
      return li;
    }));
  }
  $('shops').hidden = !shops.length;
  if (JSON.stringify(shops) === open) return;
  open = JSON.stringify(shops);
  $('shop').replaceChildren(...shops.map((s) => new Option(s.name, s.id)));
}

const forget = () => { $('quote').textContent = ''; $('joinIt').hidden = $('apart').hidden = true; };
$('shop').onchange = $('items').oninput = forget;
$('more').onsubmit = async (e) => {
  e.preventDefault();
  forget();
  const q = await send('orders/quote', { store: $('shop').value }, e.submitter ?? $('more').querySelector('button'));
  if (!q) return;
  const at = (iso) => (iso ? `${hm(iso)}쯤 도착` : '도착 시각은 로봇이 정해지면 알 수 있음');
  $('quote').textContent = `${q.refusal ? `함께 받을 수 없음 (${q.refusal})` : `함께 받으면 ${at(q.joined)}`}. 따로 받으면 ${at(q.separate)}. 요금은 아직 계산하지 않습니다.`;
  $('joinIt').hidden = !!q.refusal;
  $('apart').hidden = false;
};
const buy = (join) => async (e) => {
  if (!$('more').reportValidity()) return;
  const got = await send('orders', { store: $('shop').value, items: $('items').value, join }, e.target);
  if (!got) return;
  $('items').value = '';
  $('shops').open = false;
  forget();
  if (!got.token) return;
  try {
    localStorage.setItem('requests', JSON.stringify([got.token, ...(JSON.parse(localStorage.getItem('requests')) ?? [])].slice(0, 20)));
  } catch { /* 저장하지 못해도 새 화면으로는 갈 수 있다 */ }
  location.href = '/track.html#' + got.token;
};
$('joinIt').onclick = buy(true);
$('apart').onclick = buy(false);

$('cancel').onclick = async () => {
  if (!confirm($('cancel').dataset.riding ? '여기까지만 갈까요? 가까운 안전한 곳에 내려 드리고 운행을 끝냅니다.' : '이 요청을 취소할까요? 되돌릴 수 없습니다. 이미 실은 화물은 되가져갑니다.')) return;
  await send('cancel', {}, $('cancel'));
};
$('unshare').onclick = async () => {
  if (confirm('보호자에게 그만 보여 줄까요? 이 운행에서는 다시 켤 수 없습니다.')) await send('unshare', {}, $('unshare'));
};
timer = setInterval(load, 3000);
addEventListener('hashchange', () => location.reload());
load();
