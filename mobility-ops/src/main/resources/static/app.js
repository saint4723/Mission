// 관제 화면. 1초마다 서버 상태를 받아 그린다. 서버에서 온 글자는 textContent로만 넣는다.
const $ = (id) => document.getElementById(id);
const STATE = {
  CREATED: '접수', PLANNED: '계획됨', RUNNING: '실행 중', SUSPENDED: '보류', REPLANNING: '재계획 중', COMPLETED: '완료', FAILED: '실패', CANCELLED: '취소',
};
const TRIP = { PLANNED: '예정', RUNNING: '운행 중', COMPLETED: '완료', INTERRUPTED: '중단', CANCELLED: '취소' };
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

async function post(path, body = {}) {
  try {
    const r = await fetch('/api' + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || `요청 실패 (${r.status})`);
    $('net').textContent = '';
  } catch (e) {
    $('net').textContent = e.message;
    return;
  }
  await refresh();
}

// ---------- 지도 ----------
const map = L.map('map', { zoomControl: true }).setView([36.4801, 127.289], 14);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
const base = L.layerGroup().addTo(map);
const cars = new Map();
let mapVersion = null;
let mapRoutes = '';

async function drawMap(version, missions) {
  const active = [...new Set(missions.map((m) => m.routeId))].sort();
  const key = active.join();
  if (version === mapVersion && key === mapRoutes) return;
  const fit = version !== mapVersion || !mapRoutes;
  const d = await (await fetch('/api/map')).json();
  mapVersion = version;
  mapRoutes = key;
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
  for (const s of d.sites) {
    L.circleMarker(s.at, { radius: 5, color: '#1b2330', weight: 2, fillColor: '#ffd666', fillOpacity: 1 }).bindTooltip(text(s.name)).addTo(base);
    if (all.length) all.push(s.at);
  }
  if (fit && all.length) map.fitBounds(L.latLngBounds(all).pad(0.1));
}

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

function missionCard(m) {
  const done = m.trips.filter((x) => x.state === 'COMPLETED').length;
  const final = ['COMPLETED', 'FAILED', 'CANCELLED'].includes(m.state);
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
    final ? null : el('div', { class: 'actions' },
      m.held ? el('button', { type: 'button', textContent: '재개', onclick: () => post(`/missions/${encodeURIComponent(m.id)}/resume`) })
        : el('button', { type: 'button', textContent: '보류', onclick: () => post(`/missions/${encodeURIComponent(m.id)}/hold`) }),
      el('button', { type: 'button', textContent: '임무 취소', onclick: () => confirm(`'${m.title}' 임무를 취소할까요? 되돌릴 수 없습니다.`) && post(`/missions/${encodeURIComponent(m.id)}/cancel`) })),
    el('table', {}, el('thead', {}, el('tr', {}, ...['회차', '예정', '출발', '차량', '상태'].map((h) => el('th', { textContent: h })))), el('tbody', {}, ...rows)));
}

function vehicleCard(v) {
  const broken = v.mode === 'FAULT';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: `${v.id} ${v.name || ''}` }), el('span', { class: 'state s-' + v.mode, textContent: MODE[v.mode] })),
    el('div', { class: 'row' },
      el('span', { class: 'soft', textContent: `배터리 ${v.batteryPct}%` + (v.mode === 'MOVING' ? `, ${v.speedKph} km/h` : '') + (v.task ? `, ${v.task}` : '') }),
      el('button', { type: 'button', textContent: broken ? '수리' : '고장 내기', onclick: () => post(`/vehicles/${encodeURIComponent(v.id)}/${broken ? 'repair' : 'fault'}`) })));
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

  paint('alerts', s.alerts, () => s.alerts.map((a) => el('div', { class: 'alert' },
    el('b', { textContent: `${t(a.at)} 확인 필요` }), el('div', { textContent: a.message }),
    el('button', { type: 'button', textContent: '확인함', onclick: () => post(`/alerts/${a.seq}/ack`) }))));
  paint('missions', s.missions, () => (s.missions.length ? s.missions.map(missionCard)
    : el('p', { class: 'soft', textContent: '이 날짜에 운행할 임무가 없습니다. 배정표의 기간과 요일을 확인하세요.' })));
  paint('vehicles', s.vehicles, () => s.vehicles.map(vehicleCard));
  if (s.events.length) {
    seq = s.events.at(-1).seq;
    events = [...events, ...s.events].slice(-300);
  }
  paint('events', events.map((e) => e.seq), () => [...events].reverse().map((e) => el('li', {}, el('time', { textContent: t(e.at) }), el('span', { class: e.level, textContent: e.message }))));
  paint('config', s.config, () => [
    s.config.errors.length ? el('div', { class: 'ALERT' }, '설정 오류가 있어 적용하지 않았습니다.', el('ul', {}, ...s.config.errors.map((x) => el('li', { textContent: x })))) : el('div', { class: 'soft', textContent: '설정 파일에 오류가 없습니다.' }),
    s.config.notices.length ? el('ul', {}, ...s.config.notices.map((x) => el('li', { textContent: x }))) : '',
  ]);
  drawCars(s.vehicles);
  await drawMap(s.config.version, s.missions).catch(() => {});
}

$('speed').onchange = (e) => {
  post('/clock', { speed: Number(e.target.value) });
  e.target.blur();
};
$('reload').onclick = () => post('/config/reload');
$('reset').onsubmit = (e) => {
  e.preventDefault();
  if (confirm('지금 시뮬레이션을 끝내고 이 시각부터 다시 시작할까요? 지난 기록은 DB에 남습니다.')) post('/sim/reset', { start: $('start').value });
};
refresh();
setInterval(refresh, 1000);
