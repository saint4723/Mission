// 차량과 로봇의 상태만 보는 화면
import { $, MODE, LINK, FORM, el, t, ymd, paint, openPage } from './common.js';
import { watch } from './live.js';
import { map, drawMap, drawCars } from './map.js';
import { eventList } from './missions.js';
import { startView, showViewing } from './view.js';

const TYPE = { pbv: 'PBV', robot: '배송로봇' };
const GROUP = { ALL: '전체', WORKING: '일하는 중', IDLE: '대기', TROUBLE: '고장·정지·연결 안 됨' };
const groupOf = (v) => (v.mode === 'FAULT' || v.mode === 'HELD' || v.connection === 'DISCONNECTED' ? 'TROUBLE' : v.missionId ? 'WORKING' : 'IDLE');
let group = 'ALL', type = 'ALL', picked = null, now = null;

function filters(name, labels, value, count, set) {
  return el('div', { class: 'filters', role: 'group', ariaLabel: name }, ...Object.entries(labels).map(([k, label]) => el('button', { type: 'button', ariaPressed: String(k === value), textContent: `${label} ${count(k)}`, onclick: () => (set(k), show()) })));
}

function show() {
  if (!now) return;
  const { s, events } = now;
  const ofType = s.vehicles.filter((v) => type === 'ALL' || v.type === type);
  const list = ofType.filter((v) => group === 'ALL' || groupOf(v) === group).toSorted((a, b) => (groupOf(b) === 'TROUBLE') - (groupOf(a) === 'TROUBLE'));
  paint('filters', [s.vehicles.map((v) => [v.id, v.type, groupOf(v)]), group, type], () => [
    filters('종류', { ALL: '전체', ...TYPE }, type, (k) => s.vehicles.filter((v) => k === 'ALL' || v.type === k).length, (k) => (type = k)),
    filters('상태', GROUP, group, (k) => ofType.filter((v) => k === 'ALL' || groupOf(v) === k).length, (k) => (group = k)),
  ]);
  const work = (v) => s.missions.find((m) => m.id === v.missionId)?.title;
  paint('vehicles', [list, list.map(work), picked], () => (list.length ? list.map((v) => card(v, work(v))) : el('p', { class: 'soft', textContent: '이 조건의 차량이 없습니다.' })));
  const mine = picked ? events.filter((e) => e.agentId === picked) : events.filter((e) => e.agentId);
  $('eventTitle').textContent = picked ? `${picked} 기록` : '차량 기록';
  paint('events', [picked, mine.map((e) => e.seq), t(s.now, ymd)], () => (mine.length ? eventList(mine, s.now) : el('li', { class: 'soft', textContent: '기록이 없습니다.' })));
  drawCars(s.vehicles);
}

function card(v, work) {
  const low = v.batteryPct < 30, off = v.connection === 'DISCONNECTED';
  const pick = () => {
    picked = picked === v.id ? null : v.id;
    if (picked && v.at) map.setView(v.at, Math.max(map.getZoom(), 15));
    show();
  };
  return el('button', { type: 'button', class: 'card vehicle', ariaPressed: String(picked === v.id), onclick: pick },
    el('span', { class: 'row' }, el('b', { textContent: `${v.id} ${v.name || ''}` }), off ? el('span', { class: 'state s-FAULT', textContent: LINK.DISCONNECTED }) : el('span', { class: 'state s-' + v.mode, textContent: MODE[v.mode] + (v.mode === 'MOVING' ? ` ${v.speedKph} km/h` : '') })),
    el('span', { class: 'row' }, el('span', { class: 'soft' }, (TYPE[v.type] || v.type) + (v.form ? `, ${FORM[v.form]}` : ''), ' ', off ? null : el('span', { class: 'link ' + v.connection, textContent: LINK[v.connection] })), v.batteryPct == null ? el('span', { class: 'soft', textContent: '위치와 배터리를 모름' }) : el('span', { class: low ? 'WARN battery' : 'soft battery' }, el('progress', { max: 100, value: v.batteryPct, ariaLabel: '배터리' }), `${v.batteryPct}%`)),
    el('span', { class: work ? '' : 'soft', textContent: work ? `${work}: ${v.task}` : '맡은 일 없음' }),
    v.passengers ? el('span', { class: 'soft', textContent: `승객 ${v.passengers}명, 정원 ${v.seats}명` }) : null,
    v.hold ? el('span', { class: 'WARN', textContent: `출발하지 못함: ${v.hold}` }) : null);
}

async function start() {
  await openPage();
  startView();
  watch((s, events) => {
    now = { s, events };
    showViewing(s);
    show();
    return drawMap(s.config.version, s.missions).catch(() => {});
  });
}
start().catch(() => { $('net').textContent = '서버와 연결이 끊겼습니다. 화면을 새로 고쳐 주세요.'; });
