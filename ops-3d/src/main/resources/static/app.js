// 3D 관제: 플랫폼 서버의 운행 상태를 1초마다 받아 3D 지도에 그린다. 보기 전용이다.
// 서버에서 온 글자는 textContent로만 넣는다.
import * as maplibre from '/lib/maplibre-gl.mjs';
import { openCity, drawServices, seeThrough, START } from './city.js';
import { Roads } from './roads.js';
import { Motion } from './motion.js';
import { carLayer, scaleOf } from './models.js';
import { toLngLat, distance } from './geo.js';

const MODE = { IDLE: '대기', MOVING: '이동 중', AT_STOP: '정차', HELD: '안전 정지', FAULT: '고장' };
const TYPE = { pbv: 'PBV', robot: '배송로봇' };
const KIND = { '': '전체', 'pbv-route': '노선', drt: '호출형 PBV', 'robot-delivery': '배송로봇', 'pbv-delivery': 'PBV 화물', 'relay-delivery': '연계 배송' };
const FINAL = ['COMPLETED', 'FAILED', 'CANCELLED'];
const PAINT = { IDLE: '#7d8694', HELD: '#e39a14', FAULT: '#d0352b', pbv: '#2f7be0', robot: '#2a9a55' };
const FRAME_MS = 30; // 1초에 30장쯤이면 충분하다. 내장 그래픽과 배터리를 아낀다

const $ = (id) => document.getElementById(id);
function el(tag, props = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) k === 'class' ? (e.className = v) : (e[k] = v);
  e.append(...kids.filter((k) => k != null));
  return e;
}
const painted = {};
/** 내용이 같으면 다시 그리지 않는다. 그래야 단추를 누르는 중에 바뀌지 않는다 */
function paint(id, data, build) {
  const key = JSON.stringify(data);
  if (painted[id] === key) return;
  painted[id] = key;
  $(id).replaceChildren(...[build()].flat().filter((x) => x != null));
}
const kst = (o) => new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', ...o });
const ymd = kst({ year: 'numeric', month: 'long', day: 'numeric', weekday: 'short' }), hms = kst({ hour: '2-digit', minute: '2-digit', second: '2-digit' });
const rgb = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255);

const query = new URLSearchParams(location.search);
const simulation = query.get('view') === 'simulation';
const API = simulation ? '/api/trial' : '/api';
let kind = KIND[query.get('type')] ? query.get('type') : '';
let map, roads, state = null, run = null, services = null, servicesVersion = null, drawnServices = null, extent = [], fitted = false;
let picked = null, follow = false, tilted = true, arrived = 0, gap = 1000, opsUrl = '';
const cars = new Map(); // id → { v, motion, tag, marker }

// ---------- 받기 ----------
const get = async (path) => {
  const r = await fetch(path);
  if (!r.ok) throw Object.assign(new Error(path), { status: r.status });
  return r.json();
};

async function load() {
  try {
    const s = await get(`${API}/snapshot?after=${Number.MAX_SAFE_INTEGER}`); // 기록은 받지 않는다
    if (s.config.version !== servicesVersion) {
      services = await get(API + '/map');
      servicesVersion = s.config.version;
    }
    receive(s);
  } catch (e) {
    if (e.status === 401) notice('플랫폼 서버에 로그인하면 운행이 보입니다. 로그인한 뒤 이 창으로 돌아오세요.', '로그인하러 가기', opsUrl + '/login.html');
    else if (e.status) notice('플랫폼 서버에 연결할 수 없습니다. mobility-ops가 켜져 있는지 확인해 주세요. 켜지면 저절로 이어집니다.');
    else if (e instanceof TypeError) notice('3D 관제 앱과 연결이 끊겼습니다. ops-3d가 켜져 있는지 확인해 주세요.');
    else throw e;
  } finally {
    setTimeout(load, 1000);
  }
}

function receive(s) {
  const now = performance.now();
  if (arrived) gap = gap * 0.7 + Math.max(500, Math.min(3000, now - arrived)) * 0.3;
  arrived = now;
  if (run !== null && s.run !== run) for (const id of [...cars.keys()]) forget(id); // 시뮬레이션을 처음부터 다시 돌렸다
  run = s.run;
  state = s;
  show(now);
}

function notice(text, link, href) {
  $('notice').hidden = !text;
  if (text) paint('notice', [text, link, href], () => [el('p', { textContent: text }), link ? el('a', { class: 'button', href, textContent: link, target: href.startsWith('http') ? '_blank' : '' }) : null]);
}

// ---------- 무엇을 볼지 ----------
const typeOf = (id) => state.services.find((s) => s.id === id)?.type;
const missionOf = (v) => state.missions.find((m) => m.id === v.missionId);
/** 고른 종류의 일을 하고 있거나, 일이 없으면 그 종류의 서비스에 배정된 차량 */
const inKind = (v) => !kind || (v.missionId ? typeOf(missionOf(v)?.serviceId) === kind : state.services.some((s) => s.type === kind && s.agents.includes(v.id)));

function show(now = performance.now()) {
  const s = state, order = (v) => (v.mode === 'FAULT' || v.mode === 'HELD' ? 0 : v.missionId ? 1 : 2);
  const vehicles = s.vehicles.filter(inKind).sort((a, b) => order(a) - order(b)), here = vehicles.filter((v) => v.at);
  $('date').textContent = ymd.format(new Date(s.now));
  $('time').textContent = hms.format(new Date(s.now));
  $('speed').textContent = simulation ? (s.paused ? '멈춤' : `${s.speed}배속`) : '';
  paint('kinds', [kind], () => Object.entries(KIND).map(([k, name]) => el('button', { type: 'button', textContent: name, ariaPressed: String(k === kind), onclick: () => choose(k) })));
  paint('alerts', s.alerts.map((a) => a.seq), () => s.alerts.slice(0, 3).map((a) => el('div', { class: 'alert', textContent: a.message }))
    .concat(s.alerts.length > 3 ? el('div', { class: 'soft', textContent: `경고 ${s.alerts.length - 3}건이 더 있습니다` }) : []));
  $('count').textContent = `차량·로봇 ${vehicles.length}대`;
  paint('vehicles', [picked, vehicles.map((v) => [v.id, v.mode, v.batteryPct, v.task, missionOf(v)?.title])], () => vehicles.map(row));

  if (!simulation && s.vehicles.every((v) => !v.at)) notice('실제 운영에 연결된 차량이 아직 없습니다. 시뮬레이션의 차량은 지금 볼 수 있습니다.', '시뮬레이션 보기', link({ view: 'simulation' }));
  else if (simulation && s.paused) notice('시뮬레이션이 멈춰 있습니다. 시뮬레이션 화면에서 시작하면 차량이 움직입니다.', '시뮬레이션 화면 열기', opsUrl + '/simulation.html');
  else notice('');

  const missions = s.missions.filter((m) => !FINAL.includes(m.state) && (!kind || typeOf(m.serviceId) === kind));
  const key = JSON.stringify([servicesVersion, kind, missions.map((m) => [m.id, m.routeId, m.relay?.hubs, m.call?.boardedAt, m.delivery?.loaded, (m.call ?? m.delivery)?.result])]);
  if (key !== drawnServices) {
    drawnServices = key;
    extent = drawServices(map, services, missions, kind);
  }

  const seen = new Set(here.map((v) => v.id));
  for (const id of [...cars.keys()]) if (!seen.has(id)) forget(id);
  for (const v of here) place(v, now);
  stack();
  if (!fitted) whole();
  detail();
  map.triggerRepaint();
}

function place(v, now) {
  let c = cars.get(v.id);
  if (!c) {
    const tag = el('div', { title: '눌러서 자세히 보기', onclick: (e) => (e.stopPropagation(), pick(v.id)) });
    c = { tag, motion: new Motion(v.at, roads, v.type === 'pbv') };
    c.marker = new maplibre.Marker({ element: tag, anchor: 'bottom' }).setLngLat(toLngLat(c.motion.xy)).addTo(map);
    cars.set(v.id, c);
  }
  c.v = v;
  c.motion.move(v.at, now, gap);
  tag(c);
}
function tag(c) {
  c.tag.classList.remove('robot', ...Object.keys(MODE)); // 지도가 붙인 클래스는 그대로 둔다
  c.tag.classList.add('tag', c.v.type, c.v.mode);
  c.tag.textContent = c.v.id;
  c.tag.ariaPressed = String(c.v.id === picked);
}
function forget(id) {
  cars.get(id).marker.remove();
  cars.delete(id);
}

/** 같은 곳에 모여 있는 차량은 나란히 세우고 이름표는 위로 쌓는다. 로봇이 PBV에 타고 있으면 로봇은 그리지 않는다 */
function stack() {
  const groups = [];
  for (const c of [...cars.values()].sort((a, b) => a.v.type.localeCompare(b.v.type) || a.v.id.localeCompare(b.v.id))) {
    const g = groups.find((o) => distance(o[0].motion.target, c.motion.target) < 2);
    g ? g.push(c) : groups.push([c]);
  }
  const riding = new Set(state.missions.filter((m) => m.relay?.ridingIn && !FINAL.includes(m.state)).map((m) => m.relay.ridingIn));
  for (const g of groups) g.forEach((c, i) => {
    c.slot = i;
    c.inside = c.v.type === 'robot' && g.some((o) => riding.has(o.v.id) && o.v.missionId === c.v.missionId);
  });
}

function row(v) {
  const work = missionOf(v)?.title;
  return el('button', { type: 'button', class: 'car', ariaPressed: String(v.id === picked), onclick: () => pick(v.id) },
    el('span', { class: 'row' }, el('b', { textContent: v.id }), el('span', { class: 'state ' + (v.mode ?? ''), textContent: v.at ? MODE[v.mode] : '연결 안 됨' })),
    el('span', { class: 'soft task', textContent: work ? `${work}: ${v.task}` : '맡은 일 없음' }));
}

function detail() {
  const v = state.vehicles.find((x) => x.id === picked);
  $('detail').hidden = !v;
  if (!v) return;
  const m = missionOf(v), service = state.services.find((s) => s.id === m?.serviceId);
  const alerts = state.alerts.filter((a) => a.agentId === v.id || (m && a.missionId === m.id));
  paint('detail', [v, m?.title, service?.title, follow, alerts.map((a) => a.seq)], () => {
    const line = (name, value, c = '') => [el('dt', { textContent: name }), el('dd', { class: c, textContent: value })];
    return [
      el('div', { class: 'row' }, el('h2', { textContent: `${v.id} ${v.name ?? ''}` }), el('button', { type: 'button', textContent: '닫기', onclick: () => pick(null) })),
      el('dl', {}, ...line('종류', TYPE[v.type] ?? v.type), ...line('상태', v.at ? MODE[v.mode] + (v.mode === 'MOVING' ? `, 시속 ${v.speedKph}km` : '') : '연결 안 됨'),
        ...(v.batteryPct == null ? [] : line('배터리', `${v.batteryPct}%`, v.batteryPct < 30 ? 'low' : '')), ...line('임무', m?.title ?? '맡은 일 없음'),
        ...(m ? [...line('하는 일', v.task), ...line('서비스', service?.title ?? m.serviceId)] : [])),
      ...alerts.map((a) => el('div', { class: 'alert', textContent: a.message })),
      el('div', { class: 'buttons', style: 'margin-top: 10px' },
        v.at ? el('button', { type: 'button', textContent: '따라가기', ariaPressed: String(follow), onclick: () => ((follow = !follow), detail(), map.triggerRepaint()) }) : null,
        el('a', { class: 'button', target: '_blank', href: opsUrl + '/ops.html' + (simulation ? '?view=simulation' : ''), textContent: '관제 화면에서 조작' })),
    ];
  });
}

// ---------- 고르기와 보기 ----------
function link(change) {
  const q = new URLSearchParams(location.search);
  for (const [k, v] of Object.entries(change)) v ? q.set(k, v) : q.delete(k);
  return '/' + (q.size ? '?' + q : '');
}
function views() {
  $('view').replaceChildren(...[['실제 운영', ''], ['시뮬레이션', 'simulation']].map(([name, view]) => {
    const a = el('a', { href: link({ view }), textContent: name });
    if (simulation === !!view) a.setAttribute('aria-current', 'true');
    return a;
  }));
}
function choose(k) {
  kind = k;
  history.replaceState(null, '', link({ type: k }));
  views();
  if (picked && !inKind(state.vehicles.find((v) => v.id === picked))) pick(null);
  show();
  whole();
}
function pick(id) {
  picked = id;
  follow = false;
  for (const c of cars.values()) tag(c);
  const c = cars.get(id);
  seeThrough(map, !!c);
  if (c) {
    follow = true;
    map.easeTo({ center: toLngLat(c.motion.xy), zoom: Math.max(map.getZoom(), 17.2), duration: 700 });
  }
  show();
}
function whole() {
  follow = false;
  const at = cars.size ? [...cars.values()].map((c) => toLngLat(c.motion.target)) : extent; // 차량이 없으면 서비스 구역을 본다
  if (!at.length) return map.easeTo({ ...START, pitch: tilted ? START.pitch : 0 });
  fitted = true;
  const b = new maplibre.LngLatBounds();
  at.forEach((p) => b.extend(p));
  map.fitBounds(b, { pitch: tilted ? START.pitch : 0, bearing: tilted ? START.bearing : 0, padding: { top: 110, bottom: 60, left: 60, right: 60 }, maxZoom: 16.5, duration: 700 });
}

// ---------- 움직이기 ----------
function drawn() {
  const out = [], zoom = map.getZoom();
  for (const c of cars.values()) {
    if (c.inside) continue;
    const side = c.slot * (c.v.type === 'pbv' ? 2.9 : 1.2) * scaleOf(c.v.type, zoom), h = c.motion.heading;
    out.push({ type: c.v.type, heading: h, color: rgb(PAINT[c.v.mode] ?? PAINT[c.v.type]), xy: [c.motion.xy[0] + Math.sin(h) * side, c.motion.xy[1] - Math.cos(h) * side] });
  }
  return out;
}

let last = 0;
function tick(now) {
  requestAnimationFrame(tick);
  if (now - last < FRAME_MS) return;
  last = now;
  let moving = false;
  for (const c of cars.values()) {
    if (c.motion.step(now)) (moving = true), c.marker.setLngLat(toLngLat(c.motion.xy));
    const lift = -24 - c.slot * 23;
    if (c.lift !== lift) c.marker.setOffset([0, (c.lift = lift)]);
  }
  if (!moving) return; // 움직이는 차량이 없으면 다시 그리지 않는다
  const c = follow && cars.get(picked);
  if (c && !map.isMoving()) map.jumpTo({ center: toLngLat(c.motion.xy) });
  else map.triggerRepaint();
}

async function start() {
  views();
  opsUrl = `${location.protocol}//${location.hostname}:${(await get('/ops-address')).port}`;
  const [city, network] = await Promise.all([get('/data/city/sejong.json'), get('/data/roads/sejong.json')]);
  roads = new Roads(network);
  map = await openCity(maplibre, city, network);
  map.addLayer(carLayer(maplibre, drawn), 'buildings'); // 비치는 건물 뒤의 차량이 보이려면 건물보다 먼저 그려야 한다
  map.on('dragstart', () => ((follow = false), state && detail()));
  $('whole').onclick = whole;
  $('tilt').onclick = () => {
    tilted = !tilted;
    $('tilt').textContent = tilted ? '위에서 보기' : '비스듬히 보기';
    map.easeTo({ pitch: tilted ? START.pitch : 0, bearing: tilted ? START.bearing : 0 });
  };
  requestAnimationFrame(tick);
  load();
}
start().catch((e) => {
  console.error(e);
  notice(/webgl/i.test(e.message) ? '이 브라우저에서 3D 그래픽(WebGL)을 쓸 수 없습니다. 브라우저 설정의 하드웨어 가속(그래픽 가속)을 켜 주세요.' : '3D 지도를 열지 못했습니다. 화면을 새로 고쳐 주세요.');
});
