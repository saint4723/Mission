// 관제 화면. 1초마다 서버 상태를 받아 그린다. 서버에서 온 글자는 textContent로만 넣는다.
const $ = (id) => document.getElementById(id);
const STATE = {
  CREATED: '접수', PLANNED: '계획됨', RUNNING: '실행 중', SUSPENDED: '보류', REPLANNING: '재계획 중', COMPLETED: '완료', FAILED: '실패', CANCELLED: '취소',
};
const TRIP = { PLANNED: '예정', RUNNING: '운행 중', COMPLETED: '완료', INTERRUPTED: '중단', CANCELLED: '취소' };
const RESULT = { DELIVERED: '전달 완료', RETURNED: '반송함', FAILED: '배송 실패' };
const RESULT_STATE = { DELIVERED: 'COMPLETED', RETURNED: 'HELD', FAILED: 'FAILED' };
const TEMPERATURE = { ambient: '상온', chilled: '냉장', frozen: '냉동' };
const METHOD = { pin: '비밀번호', qr: 'QR코드' };
const FINAL = ['COMPLETED', 'FAILED', 'CANCELLED'];
const MODE = { IDLE: '대기', MOVING: '이동 중', AT_STOP: '정차', HELD: '안전 정지', FAULT: '고장' };
const kst = (opt) => new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', ...opt });
const hm = kst({ hour: '2-digit', minute: '2-digit' });
const hms = kst({ hour: '2-digit', minute: '2-digit', second: '2-digit' });
const ymd = kst({ year: 'numeric', month: 'long', day: 'numeric', weekday: 'short' });
const t = (iso, f = hm) => (iso ? f.format(new Date(iso)) : '');

function el(tag, props = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) k === 'class' ? (e.className = v) : k.startsWith('on') ? e.addEventListener(k.slice(2), v) : (e[k] = v);
  e.append(...kids.filter((k) => k != null));
  return e;
}

const token = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
const send = (path, body = {}) => fetch('/api' + path, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token() }, body: JSON.stringify(body) });

async function post(path, body) {
  try {
    const r = await send(path, body);
    if (r.status === 401) location.replace('/login.html');
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || `요청 실패 (${r.status})`);
    $('net').textContent = '';
  } catch (e) {
    $('net').textContent = e.message;
    return e.message;
  }
  await refresh();
  return null;
}

// ---------- 지도 ----------
const map = L.map('map', { zoomControl: true }).setView([36.4801, 127.289], 14);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
const base = L.layerGroup().addTo(map);
const cars = new Map();
let mapVersion = null;
let mapRoutes = '';
let fitted = false;
const parcels = L.layerGroup().addTo(map);

async function drawMap(version, missions) {
  const active = [...new Set(missions.map((m) => m.routeId).filter(Boolean))].sort();
  const key = active.join();
  if (version === mapVersion && key === mapRoutes) return;
  const fit = version !== mapVersion || !fitted;
  const r = await fetch('/api/map');
  if (!r.ok) return;
  const d = await r.json();
  mapVersion = version;
  mapRoutes = key;
  fillRequests(d);
  base.clearLayers();
  const all = [];
  const text = (s) => el('span', { textContent: s });
  for (const r of d.routes) {
    const on = active.includes(r.id);
    L.polyline(r.line, { color: on ? '#1f5fbf' : '#8a93a1', weight: on ? 5 : 2, opacity: on ? 0.6 : 0.5, dashArray: on ? null : '4 6' }).bindTooltip(text(r.title), { sticky: true }).addTo(base);
    if (!on) continue;
    all.push(...r.line);
    for (const s of r.stops) L.circleMarker(s.at, { radius: 6, color: '#1f5fbf', weight: 2, fillColor: '#fff', fillOpacity: 1 }).bindTooltip(text(s.name)).addTo(base);
  }
  for (const s of d.deliveries) {
    L.polygon(s.area, { color: '#1d6b3a', weight: 1.5, dashArray: '6 5', fillOpacity: 0.04, interactive: false }).addTo(base);
    all.push(...s.area);
  }
  for (const s of d.calls) {
    L.polygon(s.area, { color: '#1f5fbf', weight: 1.5, dashArray: '6 5', fill: false, interactive: false }).addTo(base);
    for (const z of s.noStop) L.polygon(z.area, { color: '#b3261e', weight: 1.5, fillOpacity: 0.15, bubblingMouseEvents: true }).bindTooltip(text(`정차 금지: ${z.name}`), { sticky: true }).addTo(base);
    all.push(...s.area);
  }
  for (const s of d.relays) {
    L.polygon(s.area, { color: '#7a3fa0', weight: 1.5, dashArray: '6 5', fill: false, interactive: false }).addTo(base);
    all.push(...s.area);
  }
  for (const h of d.hubs) L.circleMarker(h.at, { radius: 9, color: '#7a3fa0', weight: 3, fillColor: '#fff', fillOpacity: 1 }).bindTooltip(text(`${h.name} (${h.methods.join(', ')}, PBV ${h.capacity}대까지)`)).addTo(base);
  for (const s of d.sites) {
    L.circleMarker(s.at, { radius: 5, color: '#1b2330', weight: 2, fillColor: '#ffd666', fillOpacity: 1 }).bindTooltip(text(s.name)).addTo(base);
    if (all.length) all.push(s.at);
  }
  if (fit && all.length) {
    map.fitBounds(L.latLngBounds(all).pad(0.1));
    fitted = true;
  }
}

/** 진행 중인 배송과 호출의 출발지와 목적지 */
function drawRequests(list) {
  parcels.clearLayers();
  const pin = (at, s, go) => L.marker(at, { icon: L.divIcon({ html: el('span', { class: go ? 'pin go' : 'pin', textContent: s }), className: '', iconSize: [0, 0] }), interactive: false, keyboard: false }).addTo(parcels);
  for (const m of list) {
    const r = m.delivery || m.call;
    L.polyline(m.line, { color: m.call ? '#1f5fbf' : m.relay ? '#7a3fa0' : '#1d6b3a', weight: 3, opacity: 0.6, interactive: false }).addTo(parcels);
    if (m.call && !m.call.boardedAt) pin(r.pickup, `${m.title} 탑승`, true);
    pin(r.destination, m.call ? `${m.title} 하차` : m.title);
  }
}

// ---------- 배송 요청과 호출 ----------
let services = { deliveries: [], calls: [], relays: [] };

function options(id, list, label = (x) => x) {
  const before = $(id).value;
  $(id).replaceChildren(...list.map((v) => el('option', { value: v.id ?? v, textContent: v.name ?? v.title ?? label(v) })));
  if ([...$(id).options].some((o) => o.value === before)) $(id).value = before;
}

function fillRequests(d) {
  services = d;
  $('order').hidden = !d.deliveries.length;
  $('svcRow').hidden = d.deliveries.length < 2;
  options('svc', d.deliveries);
  fillDelivery();
  $('call').hidden = !d.calls.length;
  $('callSvcRow').hidden = d.calls.length < 2;
  options('callSvc', d.calls);
  fillCall();
  $('relay').hidden = !d.relays.length;
  $('relaySvcRow').hidden = d.relays.length < 2;
  options('relaySvc', d.relays);
  fillRelay();
}

function fillRelay() {
  const s = services.relays.find((x) => x.id === $('relaySvc').value);
  if (!s) return;
  options('relayMethod', [{ id: '', name: '가장 빠른 방식으로' }, ...s.methods]);
  options('relaySize', s.sizes);
  options('relayTemperature', s.temperatures, (x) => TEMPERATURE[x]);
  options('relayHandover', s.handoverMethods, (x) => METHOD[x]);
  $('relayWeight').max = s.maxWeightKg;
}

function fillDelivery() {
  const s = services.deliveries.find((x) => x.id === $('svc').value);
  if (!s) return;
  options('hub', s.hubs);
  options('size', s.sizes);
  options('temperature', s.temperatures, (x) => TEMPERATURE[x]);
  options('method', s.handoverMethods, (x) => METHOD[x]);
  $('weight').max = s.maxWeightKg;
}

function fillCall() {
  const s = services.calls.find((x) => x.id === $('callSvc').value);
  if (!s) return;
  $('passengers').max = s.maxPartySize;
  $('bookRow').hidden = $('bookHint').hidden = !s.advanceBookingMin;
}

/** 지도를 눌러 고르는 자리. 한 번에 한 자리만 고른다. */
let picking = null;
function picker(button, text, name) {
  const p = { at: null, pin: null };
  const show = () => {
    $(button).textContent = picking === p ? '지도를 누르세요 (취소)' : p.at ? '다시 고르기' : '지도에서 고르기';
    $(text).textContent = p.at ? `${p.at.lat.toFixed(5)}, ${p.at.lng.toFixed(5)}` : '아직 고르지 않음';
    $('map').classList.toggle('picking', !!picking);
  };
  p.set = (at) => {
    p.at = at;
    p.pin?.remove();
    p.pin = at && L.marker(at, { icon: L.divIcon({ html: el('span', { class: 'pin', textContent: name }), className: '', iconSize: [0, 0] }), interactive: false, keyboard: false }).addTo(map);
    if (picking === p) picking = null;
    show();
  };
  p.show = show;
  p.point = () => p.at && { lat: p.at.lat, lon: p.at.lng };
  $(button).onclick = () => {
    const other = picking;
    picking = picking === p ? null : p;
    other?.show();
    show();
  };
  show();
  return p;
}
const dest = picker('pickDest', 'destText', '새 수령지');
const from = picker('pickFrom', 'fromText', '새 탑승지');
const to = picker('pickTo', 'toText', '새 하차지');
const relayFrom = picker('pickRelayFrom', 'relayFromText', '새 픽업지');
const relayTo = picker('pickRelayTo', 'relayToText', '새 수령지');
map.on('click', (e) => picking?.set(e.latlng));

/** 요청을 보낸다. 거절된 이유는 양식 바로 아래에 보여 준다. */
async function request(path, body, errorId) {
  const err = await post(path, body);
  $(errorId).textContent = err || '';
  if (err) $('net').textContent = '';
  return !err;
}

$('svc').onchange = fillDelivery;
$('delivery').onsubmit = async (e) => {
  e.preventDefault();
  const ok = await request('/deliveries', {
    serviceId: $('svc').value, hub: $('hub').value, destination: dest.point(), weightKg: Number($('weight').value), size: $('size').value,
    temperature: $('temperature').value, handoverMethod: $('method').value, deadlineMin: Number($('deadline').value), noRecipient: $('noRecipient').checked,
  }, 'orderError');
  if (ok) dest.set(null);
};
$('random').onclick = () => request('/deliveries/random', { serviceId: $('svc').value }, 'orderError');

$('relaySvc').onchange = fillRelay;
$('relayForm').onsubmit = async (e) => {
  e.preventDefault();
  const ok = await request('/relays', {
    serviceId: $('relaySvc').value, pickup: relayFrom.point(), destination: relayTo.point(), weightKg: Number($('relayWeight').value), size: $('relaySize').value,
    temperature: $('relayTemperature').value, handoverMethod: $('relayHandover').value, deadlineMin: Number($('relayDeadline').value), method: $('relayMethod').value,
    noRecipient: $('relayNoRecipient').checked,
  }, 'relayError');
  if (!ok) return;
  relayFrom.set(null);
  relayTo.set(null);
};
$('relayRandom').onclick = () => request('/relays/random', { serviceId: $('relaySvc').value }, 'relayError');

$('callSvc').onchange = fillCall;
$('callForm').onsubmit = async (e) => {
  e.preventDefault();
  const ok = await request('/calls', {
    serviceId: $('callSvc').value, pickup: from.point(), dropoff: to.point(), passengers: Number($('passengers').value), pickupTime: ($('bookRow').hidden ? '' : $('bookAt').value) || null, noPassenger: $('noPassenger').checked,
  }, 'callError');
  if (!ok) return;
  from.set(null);
  to.set(null);
  $('bookAt').value = '';
};
$('callRandom').onclick = () => request('/calls/random', { serviceId: $('callSvc').value }, 'callError');

function drawCars(vehicles) {
  const seen = new Set();
  for (const v of vehicles) {
    seen.add(v.id);
    let m = cars.get(v.id);
    if (!m) {
      const tag = el('span');
      m = { tag, marker: L.marker(v.at, { icon: L.divIcon({ html: tag, className: '', iconSize: [0, 0] }), keyboard: false }).addTo(map) };
      cars.set(v.id, m);
    }
    m.marker.setLatLng(v.at);
    m.marker.setZIndexOffset(v.mode === 'FAULT' ? 1000 : v.missionId ? 500 : 0);
    m.tag.className = 'veh ' + v.mode;
    m.tag.textContent = v.id;
  }
  for (const [id, m] of cars) if (!seen.has(id)) (m.marker.remove(), cars.delete(id));
}

// ---------- 목록 ----------
const last = {};
/** 내용이 같으면 다시 그리지 않는다. 그래야 단추를 누르는 중에 바뀌지 않는다. */
function paint(id, data, build) {
  const key = JSON.stringify(data);
  if (last[id] === key) return;
  last[id] = key;
  $(id).replaceChildren(...[build()].flat());
}

function missionActions(m, what) {
  const track = m.track ? el('a', { href: '/track.html#' + m.track, target: '_blank', rel: 'noopener', textContent: '고객 화면' }) : null;
  if (FINAL.includes(m.state)) return track && el('div', { class: 'actions' }, track);
  const go = (action) => post(`/missions/${encodeURIComponent(m.id)}/${action}`);
  return el('div', { class: 'actions' }, me.role === 'VIEWER' ? null : m.held ? el('button', { type: 'button', textContent: '재개', onclick: () => go('resume') }) : el('button', { type: 'button', textContent: '보류', onclick: () => go('hold') }),
    me.role === 'VIEWER' || m.call?.onboard || m.call?.stranded || m.call?.result || m.relay?.ridingIn ? null : el('button', { type: 'button', textContent: `${what} 취소`, onclick: () => confirm(`'${m.title}' ${what === '임무' ? '임무를' : '요청을'} 취소할까요? 되돌릴 수 없습니다.`) && go('cancel') }), track);
}

function deliveryCard(m) {
  const d = m.delivery;
  const now = m.tasks.find((x) => x.state === 'RUNNING' || x.state === 'ASSIGNED') || m.tasks.find((x) => x.state === 'WAITING');
  const agent = m.tasks[0].agentId;
  const late = (d.result ? d.finishedAt : d.eta) > d.deadline && d.result !== 'FAILED';
  const when = d.result ? `, ${t(d.finishedAt)} ${RESULT[d.result]}` : d.eta && agent ? `, 도착 예상 ${t(d.eta)}` : '';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: m.title }),
      FINAL.includes(m.state) && m.state !== 'CANCELLED' ? el('span', { class: 'state s-' + RESULT_STATE[d.result], textContent: RESULT[d.result] }) : el('span', { class: 'state s-' + m.state, textContent: agent || m.state !== 'PLANNED' ? STATE[m.state] : '로봇 기다림' })),
    el('div', { class: 'soft', textContent: `${d.weightKg}kg, ${d.size}, ${TEMPERATURE[d.temperature]}, ${METHOD[d.handoverMethod]} 인증` }),
    el('div', { class: late ? 'WARN' : 'soft', textContent: `기한 ${t(d.deadline)}${when}` }),
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    FINAL.includes(m.state) || !agent ? null : el('div', { textContent: `${agent}: ${now ? now.title : ''}` }),
    missionActions(m, '배송'));
}

/** 화물이 지금 어디 있는지 */
function parcelWhere(m) {
  const r = m.relay;
  if (m.delivery.result) return '';
  if (r.ridingIn) return `화물: ${r.holder}에 실려 ${r.ridingIn}에 타고 있음`;
  if (r.holder) return `화물: ${r.holder}에 실려 있음`;
  return r.at ? `화물: ${r.at}에 있음` : '화물: 아직 픽업지에 있음';
}

function relayCard(m) {
  const d = m.delivery;
  const final = FINAL.includes(m.state);
  const working = m.relay.agents.map((a) => {
    const mine = m.tasks.filter((x) => x.agentId === a);
    const now = mine.find((x) => x.state === 'RUNNING' || x.state === 'ASSIGNED');
    const next = mine.find((x) => x.state === 'WAITING');
    return `${a}: ${now ? now.title : next ? `다음 일 기다림 (${next.title})` : '맡은 일을 마침'}`;
  });
  const late = (d.result ? d.finishedAt : d.eta) > d.deadline && d.result !== 'FAILED';
  const when = d.result ? `, ${t(d.finishedAt)} ${RESULT[d.result]}` : d.eta && m.relay.agents.length ? `, 도착 예상 ${t(d.eta)}` : '';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: m.title }),
      final && m.state !== 'CANCELLED' ? el('span', { class: 'state s-' + RESULT_STATE[d.result], textContent: RESULT[d.result] })
        : el('span', { class: 'state s-' + m.state, textContent: m.state === 'PLANNED' ? '차량 기다림' : STATE[m.state] })),
    el('div', { textContent: `${m.relay.methodName}: ${m.relay.hubs.join(', ')}` }),
    el('div', { class: 'soft', textContent: `${d.weightKg}kg, ${d.size}, ${TEMPERATURE[d.temperature]}, ${METHOD[d.handoverMethod]} 인증` }),
    el('div', { class: late ? 'WARN' : 'soft', textContent: `기한 ${t(d.deadline)}${when}` }),
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    final ? null : el('div', { textContent: parcelWhere(m) }),
    ...(final ? [] : working.map((x) => el('div', { class: 'soft', textContent: x }))),
    m.relay.ridingIn && !final ? el('div', { class: 'soft', textContent: '로봇이 PBV에서 내린 뒤에 취소할 수 있습니다.' }) : null,
    missionActions(m, '배송'));
}

function callCard(m) {
  const c = m.call;
  const now = m.tasks.find((x) => x.state === 'RUNNING' || x.state === 'ASSIGNED') || m.tasks.find((x) => x.state === 'WAITING');
  const agent = m.tasks[0].agentId;
  const final = FINAL.includes(m.state);
  const moved = [c.pickupMovedM ? `탑승지를 ${c.pickupMovedM}m` : '', c.dropoffMovedM ? `하차지를 ${c.dropoffMovedM}m` : ''].filter(Boolean).join(', ');
  const late = !c.boardedAt && c.eta && new Date(c.eta) - new Date(c.deadline) > 60000;
  const when = c.boardedAt ? `${t(c.boardedAt)} 탑승` + (c.result === 'DELIVERED' ? `, ${t(c.finishedAt)} 하차` : c.eta ? `, 하차 예상 ${t(c.eta)}` : '')
    : `${c.reserved ? '예약 ' : '탑승 예정 '}${t(c.deadline)}` + (c.eta ? `, 도착 예상 ${t(c.eta)}` : '');
  const state = !final ? (agent ? STATE[m.state] : c.reserved && m.state === 'PLANNED' ? '예약됨' : m.state === 'PLANNED' ? '차량 기다림' : STATE[m.state])
    : c.result === 'NO_SHOW' ? '미탑승' : m.state === 'COMPLETED' ? '운행 완료' : m.state === 'CANCELLED' ? '취소' : '운행 실패';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: `${m.title} (${c.passengers}명)` }), el('span', { class: 'state s-' + m.state, textContent: state })),
    el('div', { class: late ? 'WARN' : 'soft', textContent: when }),
    c.stranded && !final ? el('div', { class: 'WARN', textContent: '승객이 고장 난 차량에서 기다리는 중' }) : null,
    moved && !final ? el('div', { class: 'soft', textContent: `정차 금지 구역이라 ${moved} 옮김` }) : null,
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    final || !agent ? null : el('div', { textContent: `${agent}: ${now ? now.title : ''}` }),
    missionActions(m, '호출'));
}

const requestCard = (m) => (m.call ? callCard(m) : m.relay ? relayCard(m) : deliveryCard(m));

/** 진행 중인 임무를 먼저, 끝난 배송과 호출은 최근 10건만 보여 준다 */
function missionList(all) {
  const request = (m) => m.delivery || m.call;
  const routes = all.filter((m) => !request(m));
  const live = all.filter((m) => request(m) && !FINAL.includes(m.state));
  const done = all.filter((m) => request(m) && FINAL.includes(m.state)).reverse();
  const count = (r, kind) => done.filter((m) => m[kind] && (!r || m[kind].result === r)).length;
  const summary = [
    count(null, 'call') ? `호출 ${count(null, 'call')}건 중 ${count('DELIVERED', 'call')}건 운행` + (count('NO_SHOW', 'call') ? `, ${count('NO_SHOW', 'call')}건 미탑승` : '') : '',
    count(null, 'delivery') ? `배송 ${count(null, 'delivery')}건 중 ${count('DELIVERED', 'delivery')}건 전달, ${count('RETURNED', 'delivery')}건 반송` : '',
  ].filter(Boolean).join(' / ');
  return [
    ...live.map(requestCard),
    ...routes.map(missionCard),
    ...(done.length ? [el('h2', { textContent: '끝난 요청' }), el('div', { class: 'soft', textContent: summary })] : []),
    ...done.slice(0, 10).map(requestCard),
  ];
}

function missionCard(m) {
  const done = m.trips.filter((x) => x.state === 'COMPLETED').length;
  const rows = m.trips.map((x) => {
    const late = x.actualDeparture ? Math.floor((new Date(x.actualDeparture) - new Date(x.departure)) / 60000) : 0;
    return el('tr', {}, el('td', { textContent: x.no }), el('td', { textContent: t(x.departure) }),
      el('td', { textContent: x.actualDeparture ? t(x.actualDeparture) + (late > 0 ? ` (+${late}분)` : '') : '', className: late > 3 ? 'WARN' : '' }),
      el('td', { textContent: x.agentId || '' }), el('td', { textContent: TRIP[x.state], className: 'state s-' + x.state }));
  });
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: m.title }), el('span', { class: 'state s-' + m.state, textContent: STATE[m.state] })),
    el('div', { class: 'soft', textContent: `${t(m.startAt)} 첫차, ${m.trips.length}회 중 ${done}회 완료` }),
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    missionActions(m, '임무'),
    el('table', {}, el('thead', {}, el('tr', {}, ...['회차', '예정', '출발', '차량', '상태'].map((h) => el('th', { textContent: h })))), el('tbody', {}, ...rows)));
}

function vehicleCard(v) {
  const broken = v.mode === 'FAULT';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: `${v.id} ${v.name || ''}` }), el('span', { class: 'state s-' + v.mode, textContent: MODE[v.mode] })),
    el('div', { class: 'row' },
      el('span', { class: 'soft', textContent: `배터리 ${v.batteryPct}%` + (v.mode === 'MOVING' ? `, ${v.speedKph} km/h` : '') + (v.task ? `, ${v.task}` : '') }),
      el('button', { type: 'button', class: 'operate', textContent: broken ? '수리' : '고장 내기', onclick: () => post(`/vehicles/${encodeURIComponent(v.id)}/${broken ? 'repair' : 'fault'}`) })));
}

// ---------- 운영자 알림 ----------
/** 이 화면을 보고 있지 않아도 알 수 있게 확인할 일을 컴퓨터의 알림으로 띄운다. 켠 것은 이 브라우저에만 기억한다. */
let told = null;
const notifying = () => 'Notification' in window && Notification.permission === 'granted' && localStorage.getItem('notify') === 'on';
function showNotify() {
  $('notify').hidden = !('Notification' in window);
  $('notify').textContent = notifying() ? '알림 끄기' : '알림 켜기';
}
$('notify').onclick = async () => {
  const on = !notifying();
  if (on && (await Notification.requestPermission()) !== 'granted') $('net').textContent = '브라우저가 알림을 막고 있습니다. 주소창 왼쪽의 사이트 설정에서 알림을 허용해 주세요.';
  localStorage.setItem('notify', on ? 'on' : 'off');
  showNotify();
};
showNotify();
function tellAlerts(alerts) {
  document.title = (alerts.length ? `(${alerts.length}) ` : '') + '통합 관제';
  const fresh = told === null ? [] : alerts.filter((a) => a.seq > told);
  told = Math.max(told ?? 0, ...alerts.map((a) => a.seq));
  if (!fresh.length || !notifying()) return;
  const n = new Notification(fresh.length > 1 ? `확인할 일 ${fresh.length}건` : '확인할 일', { body: fresh.slice(0, 3).map((a) => a.message).join('\n'), tag: 'alerts', renotify: true });
  n.onclick = () => (window.focus(), n.close());
}

let seq = 0;
let run = null;
let events = [];

let busy = null;
function refresh() {
  busy = (busy || Promise.resolve()).then(load, load);
  return busy;
}

async function load() {
  let s;
  try {
    const r = await fetch('/api/snapshot?after=' + seq);
    if (r.status === 401) return location.replace('/login.html');
    if (!r.ok) throw new Error();
    s = await r.json();
    if (run !== null && s.run !== run) { // 새 시뮬레이션이 시작됨: 기록을 처음부터 다시 받는다
      seq = 0;
      events = [];
      s = await (await fetch('/api/snapshot')).json();
    }
    if ($('net').dataset.lost) $('net').textContent = $('net').dataset.lost = '';
  } catch {
    $('net').textContent = '서버와 연결이 끊겼습니다';
    $('net').dataset.lost = '1';
    return;
  }
  run = s.run;
  $('date').textContent = t(s.now, ymd);
  $('time').textContent = t(s.now, hms);
  $('pause').textContent = s.paused ? '계속' : '일시 정지';
  $('pause').onclick = () => post('/clock', { paused: !s.paused });
  if (document.activeElement !== $('speed')) $('speed').value = String(s.speed);

  tellAlerts(s.alerts);
  paint('alerts', s.alerts, () => s.alerts.map((a) => el('div', { class: 'alert' },
    el('b', { textContent: `${t(a.at)} 확인 필요` }), el('div', { textContent: a.message }),
    el('button', { type: 'button', class: 'operate', textContent: '확인함', onclick: () => post(`/alerts/${a.seq}/ack`) }))));
  paint('missions', s.missions, () => (s.missions.length ? missionList(s.missions)
    : el('p', { class: 'soft', textContent: '이 날짜에 운행할 임무가 없습니다. 배정표의 기간과 요일을 확인하세요.' })));
  paint('vehicles', s.vehicles, () => s.vehicles.map(vehicleCard));
  if (s.events.length) {
    seq = s.events.at(-1).seq;
    events = [...events, ...s.events].slice(-300);
  }
  paint('events', events.map((e) => e.seq), () => [...events].reverse().map((e) => el('li', {}, el('time', { textContent: t(e.at) }), el('span', { class: e.level, textContent: e.message + (e.actor ? ` (${e.actor})` : '') }))));
  paint('config', s.config, () => [
    el('div', { class: 'soft', textContent: s.config.webhook }),
    s.config.errors.length ? el('div', { class: 'ALERT' }, '설정 오류가 있어 적용하지 않았습니다.', el('ul', {}, ...s.config.errors.map((x) => el('li', { textContent: x })))) : el('div', { class: 'soft', textContent: '설정 파일에 오류가 없습니다.' }),
    s.config.notices.length ? el('ul', {}, ...s.config.notices.map((x) => el('li', { textContent: x }))) : '',
  ]);
  const going = s.missions.filter((m) => (m.delivery || m.call) && !FINAL.includes(m.state) && !(m.delivery || m.call).result);
  const drawn = going.map((m) => m.id + (m.call?.boardedAt ? '+' : '') + (m.relay?.hubs.join() ?? '')).join();
  if (drawn !== last.parcels) (last.parcels = drawn, drawRequests(going));
  drawCars(s.vehicles);
  await drawMap(s.config.version, s.missions).catch(() => {});
}

$('speed').onchange = (e) => {
  post('/clock', { speed: Number(e.target.value) });
  e.target.blur();
};
$('reload').onclick = applyScenarios;
$('reset').onsubmit = (e) => {
  e.preventDefault();
  if (confirm('지금 시뮬레이션을 끝내고 이 시각부터 다시 시작할까요? 지난 기록은 DB에 남습니다.')) post('/sim/reset', { start: $('start').value });
};

// ---------- 시나리오 ----------
/** 서비스 에디터에서 만든 서비스. 지금 운행하는 설정이 아니라 저장된 파일을 보여 주고, 고칠 곳을 에디터에서 연다. */
const SERVICE = { 'pbv-route': 'PBV 노선', drt: '호출형', 'robot-delivery': '배송로봇', 'relay-delivery': '연계 배송' };
const DAYS = { mon: '월', tue: '화', wed: '수', thu: '목', fri: '금', sat: '토', sun: '일' };
const EDITABLE = /^(YAML\/)?(routes|odd|fleet|services|assignments|relay-hubs|lockers)\//;
const here = ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname); // 에디터는 서버가 있는 컴퓨터에서만 열린다
let wanted = null; // 에디터가 켜지면 열 항목 { file, title }

function days(list) {
  const key = Object.keys(DAYS).filter((d) => list?.includes(d)).join();
  return { 'mon,tue,wed,thu,fri,sat,sun': '매일', 'mon,tue,wed,thu,fri': '평일', 'sat,sun': '주말' }[key] || key.split(',').map((d) => DAYS[d]).join('·');
}

/** 이미 연 에디터 탭이 있으면 그 탭을 쓴다 */
const showEditor = (editor, file) => window.open(editor.url + '/' + (file ? '#open=' + encodeURIComponent(file) : ''), 'mission-service-editor');

async function startEditor(want) {
  wanted = want;
  await call('/config/editor', {}, 'scenarioError');
  await loadScenarios();
}

function editButton(editor, file, title, label) {
  if (!here || me.role !== 'ADMIN' || (file && !EDITABLE.test(file))) return null;
  const on = editor.state === 'ON' || editor.state === 'OTHER_FOLDER';
  return el('button', { type: 'button', textContent: label, disabled: editor.state === 'STARTING', onclick: () => (on ? showEditor(editor, file) : startEditor({ file, title })) });
}

const FOLDER = { routes: '노선', odd: 'ODD 구역', fleet: '차량', services: '서비스', assignments: '배정표', 'relay-hubs': '중계거점', lockers: '무인보관함' };
const folderOf = (file) => FOLDER[file.split('/').at(-2)];

function scenarioCard(s, x) {
  const [state, word] = x.problems.length ? ['FAILED', `오류 ${x.problems.length}건`] : x.changed ? ['HELD', '반영 전'] : !x.assigned.length ? ['HELD', '차량 미배정'] : ['COMPLETED', '불러옴'];
  // 배정이 잘못된 것도 서비스의 차량 할당 단계에서 고친다
  const targets = [...new Set(x.problems.filter((p) => p.file).map((p) => (folderOf(p.file) === '배정표' ? x.file : p.file)))];
  return el('div', { class: 'scenario' },
    el('div', { class: 'row' }, el('b', { textContent: x.title }), el('span', { class: 'state s-' + state, textContent: word })),
    el('div', { class: 'soft', textContent: [SERVICE[x.type] || x.type, x.route, ...x.hours.map((h) => `${days(h.days)} ${h.from}~${h.to}`)].filter(Boolean).join(', ') }),
    el('div', { class: 'row' }, el('div', {}, ...x.assigned.map((a) => el('div', { class: 'soft', textContent: `${a.agents.join(', ')} (${a.from}~${a.to})` }))),
      targets.length ? null : editButton(s.editor, x.file, x.title, '에디터에서 열기')),
    x.problems.length ? el('ul', { class: 'ALERT' }, ...x.problems.map((p) => el('li', { textContent: p.message }))) : null,
    x.notices.length ? el('ul', { class: 'WARN' }, ...x.notices.map((p) => el('li', { textContent: p.message }))) : null,
    targets.length ? el('div', { class: 'actions' }, ...targets.map((f) => editButton(s.editor, f, x.title, `에디터에서 ${folderOf(f) || '파일'} 고치기`))) : null);
}

function editorLine(e) {
  if (!here) return el('p', { class: 'soft', textContent: '고치려면 서버가 있는 컴퓨터에서 관제 화면을 여세요. 시나리오 에디터는 그 컴퓨터에서만 열립니다.' });
  if (me.role !== 'ADMIN') return null;
  if (e.state === 'STARTING') return el('p', { class: 'soft', textContent: '시나리오 에디터를 켜는 중입니다. 처음에는 몇 분 걸릴 수 있습니다.' });
  if (e.state === 'OFF') {
    return el('div', {}, e.problem ? el('p', { class: 'ALERT', textContent: e.problem }) : null,
      el('div', { class: 'actions' }, el('span', { class: 'soft', textContent: '시나리오 에디터가 꺼져 있습니다.' }), el('button', { type: 'button', textContent: '에디터 켜기', onclick: () => startEditor(null) })));
  }
  return el('div', {},
    e.state === 'OTHER_FOLDER' ? el('p', { class: 'WARN', textContent: `에디터가 다른 폴더(${e.folder})를 고치고 있어 저장해도 여기에 나오지 않습니다. 에디터의 저장 폴더를 위의 폴더로 바꾸세요.` }) : null,
    wanted?.file ? el('div', { class: 'actions' }, el('span', { textContent: '에디터가 켜졌습니다.' }), el('button', { type: 'button', class: 'primary', textContent: `${wanted.title} 열기`, onclick: () => { showEditor(e, wanted.file); wanted = null; loadScenarios(); } }))
      : el('div', { class: 'actions' }, editButton(e, null, '', '시나리오 에디터 열기')));
}

function applyLine(s) {
  const errors = s.problems.length + s.scenarios.reduce((n, x) => n + x.problems.length, 0);
  const using = s.running ? '지금은 이전 설정으로 운행합니다.' : '그때까지는 운행하지 않습니다.';
  if (errors) return el('p', { class: 'ALERT', textContent: `저장된 설정에 오류가 ${errors}건 있습니다. 고친 뒤 운행에 반영하세요. ${using}` });
  if (!s.changed.length) return el('p', { class: 'soft', textContent: `시나리오 ${s.scenarios.length}개를 모두 불러왔습니다.` });
  return el('div', {},
    el('p', { class: 'WARN', title: s.changed.join('\n'), textContent: `저장했지만 아직 운행에 반영하지 않은 파일이 ${s.changed.length}개 있습니다. 이미 시작한 임무는 전의 설정으로 끝까지 갑니다.` }),
    me.role === 'ADMIN' ? el('div', { class: 'actions' }, el('button', { type: 'button', class: 'primary', textContent: '운행에 반영', onclick: applyScenarios })) : null);
}

async function loadScenarios() {
  let s;
  try {
    const r = await fetch('/api/scenarios');
    if (!r.ok) return;
    s = await r.json();
  } catch {
    return; // 연결이 끊긴 것은 상태를 받는 쪽이 알린다
  }
  paint('scenarios', [s, wanted], () => [
    el('div', { class: 'soft', textContent: `폴더: ${s.folder}` }),
    applyLine(s),
    ...s.problems.map((p) => el('div', { class: 'scenario' }, el('div', { class: 'ALERT', textContent: p.where ? `${p.where}: ${p.message}` : p.message }),
      p.file ? el('div', { class: 'actions' }, editButton(s.editor, p.file, folderOf(p.file) || p.file, `에디터에서 ${folderOf(p.file) || '파일'} 고치기`)) : null)),
    editorLine(s.editor) ?? '',
    ...s.scenarios.toSorted((a, b) => !!b.problems.length - !!a.problems.length).map((x) => scenarioCard(s, x)), // 고칠 것부터
  ]);
}

async function applyScenarios() {
  await post('/config/reload');
  await loadScenarios();
}

// ---------- 계정 ----------
const ROLE = { VIEWER: '보기만', OPERATOR: '운영자', ADMIN: '관리자' };
let me = {};
let target = null; // 관리자가 비밀번호를 새로 정해 줄 계정. 내 비밀번호이면 null

async function call(path, body, errorId) {
  const r = await send(path, body).catch(() => null);
  const err = !r ? '서버와 연결할 수 없습니다' : r.ok ? '' : (await r.json().catch(() => ({}))).error || `요청 실패 (${r.status})`;
  $(errorId).textContent = err;
  return !err;
}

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

$('newRole').append(...Object.entries(ROLE).map(([k, v]) => el('option', { value: k, textContent: v })));
$('newRole').value = 'OPERATOR';
$('accounts').onclick = () => ($('accountError').textContent = '', showAccounts(), $('accountBox').showModal());
$('accountClose').onclick = () => $('accountBox').close();
$('newAccount').onsubmit = async (e) => {
  e.preventDefault();
  if (!(await call('/accounts', { username: $('newName').value.trim(), password: $('newPassword').value, role: $('newRole').value }, 'accountError'))) return;
  $('newName').value = $('newPassword').value = '';
  showAccounts();
};
$('myPassword').onclick = () => askPassword(null);
$('passwordClose').onclick = () => $('passwordBox').close();
$('passwordForm').onsubmit = async (e) => {
  e.preventDefault();
  const next = $('next').value;
  const ok = target ? await call(`/accounts/${encodeURIComponent(target)}`, { password: next }, 'passwordError') : await call('/password', { current: $('current').value, next }, 'passwordError');
  if (!ok) return;
  if (!target) return location.replace('/login.html');
  $('passwordBox').close();
};
$('logout').onclick = async () => {
  await send('/logout').catch(() => null);
  location.replace('/login.html');
};

async function start() {
  me = await (await fetch('/api/session')).json();
  if (!me.username) return location.replace('/login.html');
  document.body.classList.add(me.role);
  $('who').textContent = `${me.username} (${ROLE[me.role]})`;
  refresh();
  setInterval(refresh, 1000);
  loadScenarios();
  setInterval(loadScenarios, 5000);
  window.addEventListener('focus', loadScenarios); // 에디터에서 저장하고 돌아오면 바로 보인다
}
start().catch(() => { $('net').textContent = '서버와 연결이 끊겼습니다. 화면을 새로 고쳐 주세요.'; });
