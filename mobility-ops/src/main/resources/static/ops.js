// 서비스 관제: 실제 시각으로 도는 운행을 본다. 위에서부터 조치할 경고, 서비스마다의 상태, 지도 순서로 놓는다. 시뮬레이션 화면에서 돌리는 시험 운행도 골라 볼 수 있다.
import { $, SERVICE, LINK, el, t, ymd, stamp, me, paint, openPage } from './common.js';
import { watch, post, tellAlerts, notifyButton } from './live.js';
import { drawMap, drawCars, drawRequests } from './map.js';
import { missionList, eventList } from './missions.js';
import { requestForms, fillRequests } from './requests.js';
import { SIMULATION, startView, showViewing } from './view.js';
import { days, editButton, editorLine, applyLine, folderOf, watchScenarios } from './editor.js';

const RUN = { RUNNING: ['COMPLETED', '정상'], STOPPING: ['HELD', '마무리 중'], STOPPED: ['CANCELLED', '중지'], CLOSED: ['IDLE', '운영 시간 아님'], NO_VEHICLE: ['HELD', '배정 차량 없음'], NO_LINK: ['FAILED', '연결된 차량 없음'] };
let saved = null; // 폴더에 저장된 서비스 (/api/scenarios)
let live = null; // 지금 운행하는 상태 (/api/snapshot)
let wanted = null;
let picked = null; // 이 서비스의 임무만 본다. null이면 모두
let opened = null; // 자세히 펼친 서비스
let reload;

const act = (id, action) => post(`/services/${encodeURIComponent(id)}/${action}`);

async function restart(x) {
  const others = saved.changed.filter((f) => f !== x.file).length;
  if (confirm(`'${x.title}'을(를) 저장된 설정으로 다시 시작할까요?\n떠난 차량은 종점까지 가고, 남은 회차는 새로 계획합니다.` + (others ? `\n저장했지만 반영하지 않은 다른 파일 ${others}개도 함께 반영됩니다.` : ''))) {
    await act(x.id, 'restart');
    await reload();
  }
}

function stop(x) {
  if (confirm(`'${x.title}'을(를) 중지할까요?\n새 요청을 받지 않고 다음 회차부터 떠나지 않습니다. 이미 떠난 차량과 받은 요청은 끝까지 합니다.`)) act(x.id, 'stop');
}

function progress(r) {
  if (!r) return null;
  const parts = r.type === 'pbv-route' ? [r.trips ? `오늘 ${r.trips}회 중 ${r.done}회 완료` : '오늘 남은 회차 없음', r.going ? `${r.going}회 운행 중` : '', r.next ? `다음 출발 ${t(r.next)}` : ''] : [r.going ? `진행 중인 요청 ${r.going}건` : '진행 중인 요청 없음'];
  return parts.filter(Boolean).join(', ');
}

/** 늦은 회차나 요청이 있으면 지연으로 본다 */
const isLate = (r) => r.lateMin > 0 && (r.state === 'RUNNING' || r.state === 'STOPPING');
const status = (r) => (isLate(r) ? ['HELD', `지연 ${r.lateMin}분`] : RUN[r.state]);

/** 서비스가 상태마다 몇 개인지 */
function summary(list) {
  const count = (f) => list.filter(f).length;
  const stopped = (r) => r.state === 'STOPPED' || r.state === 'STOPPING';
  const late = count(isLate), ok = count((r) => r.state === 'RUNNING' && !isLate(r)), stop = count((r) => stopped(r) && !isLate(r));
  const rest = list.length - late - ok - stop;
  const chip = (n, name, tone) => el('span', { class: 'chip' + (n ? ' s-' + tone : ' soft') }, `${name} `, el('b', { textContent: n }));
  return [
    el('div', { class: 'chips' }, chip(ok, '정상', 'COMPLETED'), chip(late, '지연', 'HELD'), chip(stop, '중지', 'CANCELLED'), rest ? chip(rest, '운행 없음', 'IDLE') : null),
    list.length && stop === list.length ? el('p', { class: 'soft', textContent: '운행하는 서비스가 없습니다. 시작을 누른 서비스만 운행합니다.' }) : null,
  ];
}

/** 차량이 실차인지 가상인지. 가상이 하나라도 있으면 눈에 띄게 알린다 */
function links(vehicles) {
  const n = (k) => vehicles.filter((v) => v.connection === k).length;
  return el('div', { class: n('VIRTUAL') ? 'links virtual' : 'links' }, n('VIRTUAL') ? el('b', { textContent: '실차가 아닌 가상 차량이 섞여 있음' }) : null,
    el('span', { textContent: Object.entries(LINK).map(([k, name]) => `${name} ${n(k)}대`).join(', ') }));
}

function serviceCard(x, r) {
  const [state, word] = r ? status(r) : x.problems.length ? ['FAILED', '운행 안 함'] : ['HELD', '반영 전'];
  const targets = [...new Set(x.problems.filter((p) => p.file).map((p) => (folderOf(p.file) === '배정표' ? x.file : p.file)))]; // 배정이 잘못된 것도 서비스의 차량 할당 단계에서 고친다
  const operate = me.role !== 'VIEWER', open = opened === x.id;
  const button = (textContent, onclick, props = {}) => el('button', { type: 'button', textContent, onclick, ...props });
  return el('div', { class: 'card service' + (picked === x.id ? ' picked' : '') },
    el('div', { class: 'row' }, el('b', { textContent: x.title }), el('span', { class: 'state s-' + state, textContent: word })),
    r ? el('div', { textContent: progress(r) }) : null,
    !SIMULATION && r?.state === 'CLOSED' ? el('div', { class: 'soft', textContent: '시작해 두었습니다. 운영 시간이 되면 운행합니다.' }) : null,
    r?.state === 'NO_LINK' ? el('div', { class: 'soft', textContent: '배정된 차량이 연결될 때까지 요청을 받지 않습니다.' }) : null,
    r?.note ? el('div', { class: 'soft', textContent: r.note }) : null,
    r?.agents.length ? el('div', { class: 'soft', textContent: `차량 ${r.agents.join(', ')}` }) : null,
    x.problems.length ? el('ul', { class: 'ALERT' }, ...x.problems.map((p) => el('li', { textContent: p.message }))) : null,
    r && x.changed ? el('div', { class: 'WARN', textContent: '저장한 변경이 아직 운행에 반영되지 않았습니다.' }) : null,
    el('div', { class: 'actions' },
      r && button(open ? '접기' : '열기', () => { opened = open ? null : x.id; picked = opened; show(); }),
      button('새로 고침', reload, { title: '저장된 설정과 상태를 다시 읽습니다' }),
      !r || !operate ? null : r.state === 'STOPPED' || r.state === 'STOPPING' ? button('시작', () => act(x.id, 'start'), { class: SIMULATION ? 'primary' : 'primary admin' }) : button('중지', () => stop(x)),
      r && button('재시작', () => restart(x), { class: 'admin', title: '저장된 설정을 다시 읽어 남은 운행을 새로 계획합니다' })),
    !SIMULATION && me.role === 'OPERATOR' && r?.state === 'STOPPED' ? el('div', { class: 'soft', textContent: '시작은 관리자가 합니다.' }) : null,
    targets.length ? el('div', { class: 'actions' }, ...targets.map((f) => editButton(saved.editor, f, x.title, `에디터에서 ${folderOf(f) || '파일'} 고치기`))) : null,
    open || !r ? el('div', { class: 'detail' },
      el('div', { class: 'soft', textContent: [SERVICE[x.type] || x.type, x.route, ...x.hours.map((h) => `${days(h.days)} ${h.from}~${h.to}`)].filter(Boolean).join(', ') }),
      ...x.assigned.map((a) => el('div', { class: 'soft', textContent: `배정 ${a.agents.join(', ')} (${a.from}~${a.to})` })),
      x.notices.length ? el('ul', { class: 'WARN' }, ...x.notices.map((p) => el('li', { textContent: p.message }))) : null,
      targets.length ? null : el('div', { class: 'actions' }, editButton(saved.editor, x.file, x.title, '에디터에서 열기'))) : null);
}

function show() {
  if (!live) return;
  if (saved) {
    // 저장된 파일에서는 지웠지만 아직 운행하는 서비스도 보인다
    const gone = live.services.filter((r) => !saved.scenarios.some((x) => x.id === r.id)).map((r) => ({ id: r.id, title: r.title, type: r.type, file: '', hours: [], assigned: [], problems: [], notices: [], changed: true }));
    const list = [...saved.scenarios, ...gone];
    const rank = (x) => (x.problems.length ? 2 : live.services.some((r) => r.id === x.id && isLate(r)) ? 1 : 0);
    paint('summary', live.services.map((r) => [r.state, r.lateMin > 0]), () => summary(live.services));
    paint('services', [saved, wanted, live.services, live.config.notices, picked, opened], () => [
      applyLine(saved, async () => { await post('/config/reload'); await reload(); }),
      ...saved.problems.map((p) => el('div', { class: 'card' }, el('div', { class: 'ALERT', textContent: p.where ? `${p.where}: ${p.message}` : p.message }),
        p.file ? el('div', { class: 'actions' }, editButton(saved.editor, p.file, folderOf(p.file) || p.file, `에디터에서 ${folderOf(p.file) || '파일'} 고치기`)) : null)),
      ...list.toSorted((a, b) => rank(b) - rank(a)).map((x) => serviceCard(x, live.services.find((r) => r.id === x.id))), // 고칠 것, 늦는 것부터
      editorLine(saved.editor),
      live.config.notices.length ? el('ul', { class: 'soft' }, ...live.config.notices.map((x) => el('li', { textContent: x }))) : null,
      el('div', { class: 'soft', textContent: `설정 폴더: ${saved.folder}` }),
    ]);
  }
  const missions = picked ? live.missions.filter((m) => m.serviceId === picked) : live.missions;
  $('missionTitle').textContent = picked ? `임무: ${live.services.find((r) => r.id === picked)?.title ?? ''}` : '임무';
  paint('missions', missions, () => (missions.length ? missionList(missions) : el('p', { class: 'soft', textContent: picked ? '이 서비스의 임무가 없습니다.' : '진행하는 임무가 없습니다.' })));
  drawRequests(missions);
  drawMap(live.config.version, missions, fillRequests).catch(() => {});
}

async function start() {
  await openPage();
  startView();
  if (!SIMULATION) notifyButton();
  requestForms($('requests'), false);
  reload = watchScenarios((s, w) => {
    saved = s;
    wanted = w;
    show();
  });
  watch((s, events) => {
    live = s;
    showViewing(s);
    if (!SIMULATION) {
      tellAlerts(s.alerts); // 시뮬레이션의 경고는 컴퓨터 알림으로 띄우지 않는다
      paint('links', s.vehicles.map((v) => v.connection), () => links(s.vehicles));
      $('webhook').textContent = s.config.webhook;
    }
    paint('alerts', [s.alerts, t(s.now, ymd)], () => (!s.alerts.length ? el('div', { class: 'calm', textContent: '조치할 경고가 없습니다.' }) : [el('b', { class: 'ALERT', textContent: `조치할 경고 ${s.alerts.length}건` }), ...s.alerts.toReversed().map((a) => el('div', { class: 'alert' },
      el('time', { textContent: stamp(a.at, s.now) }), el('div', { textContent: a.message }),
      el('button', { type: 'button', class: 'operate', textContent: '확인함', onclick: () => post(`/alerts/${a.seq}/ack`) })))]));
    paint('events', [events.map((e) => e.seq), t(s.now, ymd)], () => eventList(events, s.now));
    drawCars(s.vehicles);
    show();
  });
}
start().catch(() => { $('net').textContent = '서버와 연결이 끊겼습니다. 화면을 새로 고쳐 주세요.'; });
