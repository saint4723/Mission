// 시뮬레이션: 서비스 에디터에서 저장한 서비스를 관제와 따로 돌려 보고, 문제가 보이면 에디터의 그 항목을 연다.
// 에디터는 이 화면을 #run=<서비스 id>로 연다. 그러면 저장된 설정으로 바로 돌린다.
import { $, MODE, el, t, me, paint, openPage } from './common.js';
import { watch, post } from './live.js';
import { wireClock, showClock } from './clock.js';
import { drawMap, drawCars, drawInfra, drawRequests } from './map.js';
import { missionList, eventList } from './missions.js';
import { incidentList, incidentKey } from './incidents.js';
import { setPlaces, placesVersion } from './places.js';
import { requestForms, fillRequests } from './requests.js';
import { editButton, editorLine, folderOf, watchScenarios } from './editor.js';

const DAY = ['sun', 'mon', 'tue', 'wed', 'thu', 'fri', 'sat'];
const LATE_MIN = 3;
let saved = null; // 폴더에 저장된 서비스
let live = null; // 시험 운행의 상태
let wanted = null;
let reload;

const picked = () => $('service').value;

/** 이 서비스가 다음에 운행하는 날, 문 열기 30분 전. 배정이 없으면 null */
function firstRun(x) {
  for (const a of x.assigned) {
    const today = new Date(Date.now() + 9 * 3600_000).toISOString().slice(0, 10); // 지금 배정 기간 안이면 오늘부터 찾는다
    const day = new Date((a.from < today && today <= a.to ? today : a.from) + 'T00:00Z'), end = new Date(a.to + 'T00:00Z');
    for (let i = 0; i < 14 && day <= end; i++, day.setUTCDate(day.getUTCDate() + 1)) {
      const open = x.hours.filter((h) => h.days?.includes(DAY[day.getUTCDay()])).map((h) => h.from).sort()[0];
      if (!open) continue;
      const [h, m] = open.split(':').map(Number);
      const min = Math.max(0, h * 60 + m - 30);
      return `${day.toISOString().slice(0, 10)}T${String(Math.floor(min / 60)).padStart(2, '0')}:${String(min % 60).padStart(2, '0')}`;
    }
  }
  return null;
}

function pick(id) {
  $('service').value = id;
  if ($('service').value !== id) $('service').value = '';
  const x = saved?.scenarios.find((s) => s.id === picked());
  const at = x && firstRun(x);
  if (at) $('start').value = at;
  show();
}

async function run() {
  $('run').disabled = true;
  await post('/sim/reset', { start: $('start').value });
  await reload();
  $('run').disabled = false;
}

/** 에디터가 #run=으로 열었으면 그 서비스를 골라 바로 돌린다 */
async function fromEditor() {
  const id = new URLSearchParams(location.hash.slice(1)).get('run');
  if (id === null || me.role === 'VIEWER') return;
  history.replaceState(null, '', location.pathname); // 새로 고쳤을 때 다시 돌지 않게
  await reload();
  pick(id);
  await run();
}

function settings() {
  const targets = (p) => (p.file ? el('div', { class: 'actions' }, editButton(saved.editor, p.file, folderOf(p.file) || p.file, `에디터에서 ${folderOf(p.file) || '파일'} 고치기`)) : null);
  const problems = [...saved.problems, ...saved.scenarios.flatMap((x) => x.problems.map((p) => ({ ...p, title: x.title })))];
  const x = saved.scenarios.find((s) => s.id === picked());
  return [
    problems.length ? el('p', { class: 'ALERT', textContent: `저장된 설정에 오류가 ${problems.length}건 있어 돌릴 수 없습니다. 고친 뒤 다시 돌려 주세요.` })
      : saved.changed.length ? el('div', { class: 'alert note' }, el('div', { textContent: '에디터에서 저장한 변경이 이 시험 운행에 아직 들어가지 않았습니다.' }), el('button', { type: 'button', class: 'operate', textContent: '바뀐 설정으로 다시 돌리기', onclick: run })) : null,
    ...problems.map((p) => el('div', { class: 'card' }, el('div', { class: 'ALERT', textContent: (p.title || p.where ? `${p.title || p.where}: ` : '') + p.message }), targets(p))),
    x ? el('div', { class: 'actions' }, editButton(saved.editor, x.file, x.title, '에디터에서 이 서비스 고치기')) : null,
    editorLine(saved.editor),
  ];
}

/** 이 운행에서 고칠 만한 점: 계획할 때 본 문제, 늦거나 못 간 회차, 못 한 요청, 확인할 일 */
function findings(missions) {
  const out = [];
  const add = (m, level, text) => out.push({ service: m?.serviceId, level, text });
  for (const m of missions) {
    if (m.warning) add(m, 'WARN', `${m.title}: ${m.warning}`);
    const late = m.trips.filter((x) => x.actualDeparture && new Date(x.actualDeparture) - new Date(x.departure) > LATE_MIN * 60000);
    if (late.length) add(m, 'WARN', `${m.title}: ${late.length}개 회차가 ${LATE_MIN}분 넘게 늦게 출발 (${late.map((x) => x.name).join(', ')})`);
    const lost = m.trips.filter((x) => x.state === 'CANCELLED' || x.state === 'INTERRUPTED');
    if (lost.length) add(m, 'ALERT', `${m.title}: ${lost.length}개 회차를 끝까지 운행하지 못함`);
    const r = m.delivery || m.call;
    if (r?.result === 'FAILED' && m.state !== 'CANCELLED') add(m, 'ALERT', `${m.title}: 요청을 끝내지 못함`);
    if (m.delivery?.result && m.delivery.result !== 'FAILED' && m.delivery.finishedAt > m.delivery.deadline) add(m, 'WARN', `${m.title}: 기한보다 늦게 끝남`);
  }
  for (const a of live.alerts) {
    const m = live.missions.find((x) => x.id === a.missionId);
    if (!picked() || m?.serviceId === picked()) add(m, 'ALERT', `${t(a.at)} ${a.message}`);
  }
  return out;
}

function show() {
  if (saved) paint('services', [saved, wanted, picked()], settings);
  if (!live) return;
  const missions = picked() ? live.missions.filter((m) => m.serviceId === picked()) : live.missions;
  const found = findings(missions);
  const fileOf = (id) => saved?.scenarios.find((x) => x.id === id);
  paint('findings', [found, saved?.editor], () => (found.length ? found.map((f) => {
    const x = fileOf(f.service);
    return el('div', { class: 'card' }, el('div', { class: f.level, textContent: f.text }), x ? el('div', { class: 'actions' }, editButton(saved.editor, x.file, x.title, '에디터에서 고치기')) : null);
  }) : el('p', { class: 'soft', textContent: '지금까지 문제가 없습니다.' })));
  const service = live.services.find((r) => r.id === picked());
  $('missionTitle').textContent = service ? `임무: ${service.title}` : '임무';
  paint('missions', [missions, placesVersion, live.vehicles.filter((v) => v.seats && !v.missionId && v.mode === 'IDLE').map((v) => v.id)], () => (missions.length ? missionList(missions, live.services, live.vehicles) : el('p', { class: 'soft', textContent: '이 날짜에 운행할 임무가 없습니다. 호출과 배송은 왼쪽에서 요청을 넣고, 노선은 배정표의 기간과 요일을 확인하세요.' })));
  drawRequests(missions);
  drawMap(live.config.version, missions, (d) => (fillRequests(d), setPlaces(d))).catch(() => {});
}

const vehicle = (v) => el('div', { class: 'row line' },
  el('span', {}, el('b', { textContent: v.id }), ' ', el('span', { class: 'state s-' + v.mode, textContent: MODE[v.mode] })),
  el('span', { class: 'actions operate' }, ...(v.mode === 'FAULT' ? [['repair', '수리', '바로 고칩니다']] : [['fault', '기계 고장', '현장에서 고쳐야 풀립니다'], ['fault-software', 'SW 고장', '원격 재기동으로 풀립니다'],
    ...(!v.seats ? [] : v.hold ? [['unjam', '문 치우기', '문에 걸린 것을 치웁니다']] : [['jam', '문 걸림', '다음에 문을 닫을 때 무언가 걸립니다']])])
    .map(([k, textContent, title]) => el('button', { type: 'button', textContent, title, onclick: () => post(`/vehicles/${encodeURIComponent(v.id)}/${k}`) }))));

const infraUnit = (u) => el('div', { class: 'row line' },
  el('span', {}, el('b', { textContent: u.name }), ' ', el('span', { class: 'state s-' + (u.fault ? 'FAULT' : 'IDLE'), textContent: u.fault ? '장애' : '정상' })),
  el('span', { class: 'actions operate' }, ...(u.fault ? [['repair', '수리', '바로 고칩니다']] : [['fault', '기계 고장', '현장에서 고쳐야 풀립니다'], ['fault-software', 'SW 고장', '원격 재기동으로 풀립니다']])
    .map(([k, textContent, title]) => el('button', { type: 'button', textContent, title, onclick: () => post(`/infra/${encodeURIComponent(u.id)}/${k}`) }))));

async function start() {
  await openPage();
  requestForms($('requests'));
  wireClock(run);
  $('service').onchange = () => pick(picked());
  reload = watchScenarios((s, w) => {
    saved = s;
    wanted = w;
    const before = picked();
    paint('service', s.scenarios.map((x) => [x.id, x.title]), () => [el('option', { value: '', textContent: '모두' }), ...s.scenarios.map((x) => el('option', { value: x.id, textContent: x.title }))]);
    $('service').value = s.scenarios.some((x) => x.id === before) ? before : '';
    show();
  });
  watch((s, events) => {
    live = s;
    showClock(s);
    paint('incidents', incidentKey(s), () => incidentList(s));
    paint('vehicles', s.vehicles.map((v) => [v.id, v.mode, v.hold]), () => s.vehicles.map(vehicle));
    $('infraTitle').hidden = !s.infra.length;
    paint('infra', s.infra, () => s.infra.map(infraUnit));
    drawInfra(s.infra);
    paint('events', events.map((e) => e.seq), () => eventList(events));
    drawCars(s.vehicles);
    show();
  });
  window.addEventListener('hashchange', fromEditor);
  await fromEditor();
}
start().catch(() => { $('net').textContent = '서버와 연결이 끊겼습니다. 화면을 새로 고쳐 주세요.'; });
