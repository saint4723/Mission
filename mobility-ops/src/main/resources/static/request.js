// 고객 요청 화면. 차량을 부르거나 물건을 보내고, 이 브라우저에서 넣은 요청의 상황을 모아 보여 준다.
import { zoneLabels } from './zones.js';
import { recommend, drawPoints, pointButtons } from './points.js';

const $ = (id) => document.getElementById(id);
const TEMPERATURE = { ambient: '상온', chilled: '냉장', frozen: '냉동' };
const METHOD = { pin: '비밀번호', qr: 'QR코드' };
const SIZE = { S: '작음 (S)', M: '보통 (M)', L: '큼 (L)' };
const KIND = {
  call: { from: '타는 곳', to: '내리는 곳', go: '차량 부르기', path: '/api/request/calls', none: '지금 운영하는 호출 서비스가 없습니다.' },
  delivery: { from: '보내는 곳', to: '받는 곳', go: '배송 맡기기', path: '/api/request/deliveries', none: '지금 운영하는 배송 서비스가 없습니다.' },
  order: { from: '가게', to: '받는 곳', go: '주문하기', path: '/api/request/orders', none: '지금 주문을 받는 가게가 없습니다.' },
};
const kst = (opt) => new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', ...opt });
const hm = kst({ hour: '2-digit', minute: '2-digit' });
const full = kst({ month: 'long', day: 'numeric', weekday: 'short', hour: '2-digit', minute: '2-digit' });
/** 한국 시각을 datetime-local 칸에 넣을 모양으로 */
const local = (ms) => new Date(ms + 9 * 3600_000).toISOString().slice(0, 16);

const csrf = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
let info, kind = ['#delivery', '#order'].includes(location.hash) ? location.hash.slice(1) : 'call';
let next = 'from'; // 지도를 누르면 정해질 자리
const spot = { from: null, to: null };
const pins = {};
/** 고른 자리마다 추천받은 승차점. 차량을 부를 때만 쓴다. at: 어느 자리에서 물은 것인지, list: 아직 모르면 null */
const points = { from: null, to: null };

function el(tag, props = {}, ...kids) {
  const e = document.createElement(tag);
  Object.assign(e, props);
  e.append(...kids);
  return e;
}

// ---------- 지도 ----------
const map = L.map('map', { zoomSnap: 0.5 }).setView([36.4801, 127.289], 14);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
const areas = L.layerGroup().addTo(map);
const pointLayer = L.layerGroup().addTo(map);
const nameZones = zoneLabels(map);
map.on('click', (e) => put(kind === 'order' ? 'to' : next, [e.latlng.lat, e.latlng.lng]));

const services = () => ({ call: info.calls, delivery: info.deliveries, order: info.orders })[kind].services;
/** 고를 수 있는 곳. 주문할 때의 출발지는 가게다 */
const spots = (key) => (kind === 'order' && key === 'from' ? info.orders.shops : kind === 'call' ? info.places : [...info.deliveries.lockers.map((l) => ({ ...l, locker: l.id })), ...info.places]);
/** 고른 자리가 무인보관함이면 그 id */
const lockerOf = (key) => (spot[key] ? spots(key)[placeAt(key, spot[key])]?.locker ?? null : null);
const placeAt = (key, at) => spots(key).findIndex((p) => p.at[0] === at[0] && p.at[1] === at[1]);

/** key 자리를 정한다. 아직 비어 있는 다른 자리가 있으면 다음에는 그 자리를 고른다. */
function put(key, at) {
  spot[key] = at;
  const other = key === 'from' ? 'to' : 'from';
  next = at && !spot[other] ? other : key;
  $('error').textContent = '';
  $('hold').hidden = true;
  drawSpots();
}

function drawSpots() {
  const k = KIND[kind];
  for (const key of ['from', 'to']) {
    $(key + 'Label').textContent = k[key];
    const at = spot[key], i = at ? placeAt(key, at) : -1;
    $(key).querySelector('[value=map]').hidden = !at || i >= 0;
    $(key).value = !at ? '' : i >= 0 ? String(i) : 'map';
    pins[key]?.remove();
    delete pins[key];
    if (!at) continue;
    const tag = el('span', { className: key === 'to' ? 'pin go' : 'pin', textContent: k[key] });
    pins[key] = L.marker(at, { icon: L.divIcon({ html: tag, className: '', iconSize: [0, 0] }), draggable: !(kind === 'order' && key === 'from'), keyboard: false }).addTo(map);
    pins[key].on('dragend', (e) => put(key, [e.target.getLatLng().lat, e.target.getLatLng().lng]));
  }
  drawChoices();
  if (kind === 'order') next = 'to';
  $('hint').textContent = `지도를 눌러 ${k[next]}을 ${spot[next] ? '바꾸거나 표시를 끌어 옮기세요' : '정하세요'}.` + (kind !== 'call' && info.deliveries.lockers.length ? ' 문 앞 대신 무인보관함에서 맡기고 찾으려면 목록에서 고르세요.' : '');
}

/** 차량을 부를 때, 고른 자리에서 걸어갈 수 있는 승차점을 추천받아 고르게 한다 */
function drawChoices() {
  pointLayer.clearLayers();
  for (const key of ['from', 'to']) {
    const at = kind === 'call' ? spot[key] : null, box = $(key + 'Points');
    box.hidden = !at;
    if (!at) continue;
    if (points[key]?.at !== at) findPoints(key, at);
    const p = points[key], choose = (i) => {
      p.chosen = i;
      drawChoices();
      map.fitBounds(L.latLngBounds([at, ...p.list.map((x) => x.at)]).pad(0.4), { maxZoom: 17 }); // 고른 자리 둘레를 보여 준다
    };
    box.setAttribute('aria-label', key === 'from' ? '탈 승차점' : '내릴 승차점');
    box.replaceChildren(el('span', { textContent: key === 'from' ? '탈 승차점' : '내릴 승차점' }),
      ...(p.list ? pointButtons(p.list, p.chosen, choose) : [el('span', { className: p.error ? 'WARN' : 'soft', textContent: p.error ?? '찾는 중' })]));
    if (p.list) drawPoints(pointLayer, p.list, p.chosen, choose);
  }
}

async function findPoints(key, at) {
  const mine = points[key] = { at, list: null, chosen: 0 };
  try {
    mine.list = await recommend('/api/request/points', at);
  } catch (x) {
    mine.error = x instanceof TypeError ? '서버와 연결할 수 없습니다' : x.message;
  }
  if (points[key] === mine) drawChoices();
}

function drawAreas() {
  areas.clearLayers();
  for (const s of services()) L.polygon(s.area, { color: s.closed ? '#8a93a1' : '#1f5fbf', weight: 2, dashArray: '6 5', fillOpacity: 0.04, interactive: false }).addTo(areas);
  const all = services().flatMap((s) => s.area);
  if (all.length) map.fitBounds(L.latLngBounds(all).pad(0.02));
  nameZones(services().map((s) => ({ area: s.area, text: `${s.title} · ${{ call: '호출', delivery: '배송', order: '배달' }[kind]} 구역`, color: s.closed ? '#5b6472' : '#1f5fbf' })));
}

function options(id, list, names) {
  $(id).replaceChildren(...list.map((v) => el('option', { value: v, textContent: names[v] ?? v })));
}

// ---------- 양식 ----------
function show() {
  $('tabCall').setAttribute('aria-pressed', kind === 'call');
  $('tabDelivery').setAttribute('aria-pressed', kind === 'delivery');
  $('tabOrder').setAttribute('aria-pressed', kind === 'order');
  $('tabOrder').hidden = !info.orders.shops.length;
  $('orderFields').hidden = kind !== 'order';
  $('callFields').hidden = kind !== 'call';
  $('deliveryFields').hidden = kind !== 'delivery';
  // 숨은 칸의 값이 틀렸다고 보내기를 막지 않게 한다
  for (const x of document.querySelectorAll('.fields input, .fields select, .fields textarea')) x.disabled = x.closest('.fields').hidden;
  $('go').textContent = KIND[kind].go;
  $('error').textContent = '';
  $('hold').hidden = true;
  fillSpots();
  drawSpots();
  drawAreas();
  drawOpen();
}

/** 지금 시각과, 요청을 받지 않는 서비스 */
function drawOpen() {
  const c = info;
  $('clock').textContent = `플랫폼 시각 ${full.format(new Date(c.now))}` + (c.paused ? ' (시계가 멈춰 있어 요청해도 차량이 움직이지 않습니다)' : c.speed > 1 ? ` (${c.speed}배로 빠르게 가는 시험 시계)` : '');
  const list = services(), shut = list.filter((s) => s.closed);
  $('closed').textContent = !list.length ? KIND[kind].none : shut.map((s) => `${s.title}: ${s.closed}`).join('\n');
  // 닫혀 있어도 예약은 할 수 있다
  $('go').disabled = !list.length || (shut.length === list.length && !(kind === 'call' && $('timing').value === 'book'));
}

function fillSpots() {
  for (const key of ['from', 'to']) {
    const shop = kind === 'order' && key === 'from';
    if (shop && spot.from && placeAt('from', spot.from) < 0) spot.from = null;
    $(key).replaceChildren(el('option', { value: '', textContent: shop ? '가게를 고르세요' : '지도를 누르거나 고르세요' }), el('option', { value: 'map', textContent: '지도에서 고른 곳', hidden: true }), ...spots(key).map((p, i) => el('option', { value: i, textContent: p.locker ? `무인보관함: ${p.name}` : p.name })));
    $(key).onfocus = () => { next = shop ? 'to' : key; };
    $(key).onchange = () => put(key, $(key).value === '' ? null : spots(key)[$(key).value].at);
  }
}

function fill() {
  $('passengers').max = info.calls.maxPassengers;
  $('whenRow').hidden = !info.calls.bookingMin;
  $('assist').querySelector('[value=WHEELCHAIR]').hidden = !info.calls.wheelchair;
  $('weight').max = info.deliveries.maxWeightKg;
  options('size', info.deliveries.sizes, SIZE);
  options('temperature', info.deliveries.temperatures, TEMPERATURE);
  options('method', info.deliveries.handoverMethods, METHOD);
  options('orderMethod', info.orders.handoverMethods, METHOD);
}

$('timing').onchange = () => {
  const book = $('timing').value === 'book';
  $('bookRow').hidden = !book;
  $('bookAt').required = book;
  if (book && info) {
    const now = Date.parse(info.now);
    $('bookAt').min = local(now);
    $('bookAt').max = local(now + info.calls.bookingMin * 60_000);
    $('bookAt').value = local(Math.ceil((now + 3600_000) / 600_000) * 600_000); // 한 시간쯤 뒤, 10분 단위
  }
  drawOpen();
};
// 보호자를 정해 둔 것은 이 브라우저에 남겨 다음에 부를 때도 쓴다
$('guardianOn').checked = localStorage.getItem('guardian') === '1';
$('guardianOn').onchange = () => localStorage.setItem('guardian', $('guardianOn').checked ? '1' : '');
const pick = (k) => () => { kind = k; history.replaceState(null, '', '#' + k); if (info) show(); };
$('tabCall').onclick = pick('call');
$('tabDelivery').onclick = pick('delivery');
$('tabOrder').onclick = pick('order');

$('form').onsubmit = (e) => {
  e.preventDefault();
  ask(false);
};
$('hold').onclick = () => $('form').reportValidity() && ask(true);

/** 요청을 보낸다. hold: 보낼 차량이 없으면 날 때까지 기다린다 */
async function ask(hold) {
  const at = (key) => {
    const p = kind === 'call' && points[key]?.at === spot[key] ? points[key] : null, where = p?.list?.[p.chosen].at ?? spot[key];
    return where && { lat: where[0], lon: where[1] };
  };
  const shop = kind === 'order' && spot.from ? info.orders.shops[placeAt('from', spot.from)] : null;
  const body = kind === 'order' ? { service: shop?.service, store: shop?.id, items: $('items').value, destination: at('to'), toLocker: lockerOf('to'), handoverMethod: $('orderMethod').value } : kind === 'call'
    ? { pickup: at('from'), dropoff: at('to'), passengers: Number($('passengers').value), pickupTime: $('timing').value ? $('bookAt').value : null, hold, guardian: $('guardianOn').checked, assist: $('assist').value || null }
    : { pickup: at('from'), destination: at('to'), fromLocker: lockerOf('from'), toLocker: lockerOf('to'), weightKg: Number($('weight').value), size: $('size').value, temperature: $('temperature').value, handoverMethod: $('method').value, deadlineMin: Number($('deadline').value) };
  $('error').textContent = '';
  $('hold').hidden = true;
  $('go').disabled = true;
  try {
    const r = await fetch(KIND[kind].path, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrf() }, body: JSON.stringify(body) });
    const got = await r.json().catch(() => ({}));
    $('hold').hidden = !(got.canHold && kind === 'call');
    if (!r.ok) throw new Error(got.error || `요청하지 못했습니다 (${r.status})`);
    remember([got.token, ...mine()]);
    location.href = '/track.html#' + got.token;
  } catch (x) {
    $('error').textContent = x instanceof TypeError ? '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.' : x.message;
    $('go').disabled = false;
  }
}

// ---------- 내 요청 ----------
/** 요청을 볼 열쇠는 이 브라우저에만 남긴다 */
function mine() {
  try {
    return JSON.parse(localStorage.getItem('requests')) ?? [];
  } catch {
    return [];
  }
}
const remember = (list) => localStorage.setItem('requests', JSON.stringify(list.slice(0, 20)));

async function drawMine() {
  const got = await Promise.all(mine().map(async (token) => {
    const r = await fetch('/api/track/' + encodeURIComponent(token));
    return { token, gone: r.status === 404, t: r.ok ? await r.json() : null };
  }));
  const gone = new Set(got.filter((x) => x.gone).map((x) => x.token)); // 시뮬레이션을 새로 시작하면 지난 요청은 없어진다
  if (gone.size) remember(mine().filter((x) => !gone.has(x)));
  const seen = got.filter((x) => x.t), done = seen.filter((x) => x.t.done).slice(0, 3);
  const list = [...seen.filter((x) => !x.t.done), ...done];
  $('mine').hidden = !list.length;
  $('mineList').replaceChildren(...list.map(({ token, t }) => el('li', {}, el('a', { href: '/track.html#' + token }, el('b', { textContent: t.title }),
    el('span', { textContent: t.status + (t.eta ? `, 도착 예상 ${hm.format(new Date(t.eta))}` : '') })))));
}

async function load() {
  try {
    const r = await fetch('/api/request');
    if (r.status === 401 || r.status === 403) {
      $('form').hidden = true;
      $('closed').replaceChildren('지금은 운영자로 로그인해야 요청할 수 있습니다. ', el('a', { href: '/login.html', textContent: '로그인' }));
      return;
    }
    if (!r.ok) throw new Error();
    const first = !info;
    info = await r.json();
    if (first) (fill(), show());
    else drawOpen();
    await drawMine();
    $('net').textContent = '';
  } catch {
    $('net').textContent = '서버와 연결이 끊겼습니다. 다시 연결하는 중입니다.';
  }
}
load();
setInterval(load, 3000);
