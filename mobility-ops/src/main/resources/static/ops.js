// 서비스 관제: 서비스마다 상태를 보고 시작, 중지, 다시 시작한다. 시험은 따로 도는 시뮬레이션 화면에서 한다.
import { $, SERVICE, el, t, me, paint, openPage } from './common.js';
import { watch, post, tellAlerts, notifyButton } from './live.js';
import { wireClock, showClock } from './clock.js';
import { drawMap, drawCars, drawRequests } from './map.js';
import { missionList, eventList } from './missions.js';
import { requestForms, fillRequests } from './requests.js';
import { days, editButton, editorLine, applyLine, folderOf, watchScenarios } from './editor.js';

const RUN = { RUNNING: ['RUNNING', '운행 중'], STOPPING: ['HELD', '마무리 중'], STOPPED: ['CANCELLED', '중지됨'], CLOSED: ['IDLE', '운영 시간 아님'], NO_VEHICLE: ['HELD', '배정 차량 없음'] };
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

function serviceCard(x, r) {
  const [state, word] = r ? RUN[r.state] : x.problems.length ? ['FAILED', '운행 안 함'] : ['HELD', '반영 전'];
  const targets = [...new Set(x.problems.filter((p) => p.file).map((p) => (folderOf(p.file) === '배정표' ? x.file : p.file)))]; // 배정이 잘못된 것도 서비스의 차량 할당 단계에서 고친다
  const operate = me.role !== 'VIEWER', open = opened === x.id;
  const button = (textContent, onclick, props = {}) => el('button', { type: 'button', textContent, onclick, ...props });
  return el('div', { class: 'card service' + (picked === x.id ? ' picked' : '') },
    el('div', { class: 'row' }, el('b', { textContent: x.title }), el('span', { class: 'state s-' + state, textContent: word })),
    r ? el('div', { textContent: progress(r) }) : null,
    r?.note ? el('div', { class: 'soft', textContent: r.note }) : null,
    r?.agents.length ? el('div', { class: 'soft', textContent: `차량 ${r.agents.join(', ')}` }) : null,
    x.problems.length ? el('ul', { class: 'ALERT' }, ...x.problems.map((p) => el('li', { textContent: p.message }))) : null,
    r && x.changed ? el('div', { class: 'WARN', textContent: '저장한 변경이 아직 운행에 반영되지 않았습니다.' }) : null,
    el('div', { class: 'actions' },
      r && button(open ? '접기' : '열기', () => { opened = open ? null : x.id; picked = opened; show(); }),
      button('새로 고침', reload, { title: '저장된 설정과 상태를 다시 읽습니다' }),
      !r || !operate ? null : r.state === 'STOPPED' || r.state === 'STOPPING' ? button('시작', () => act(x.id, 'start'), { class: 'primary' }) : button('중지', () => stop(x)),
      r && button('재시작', () => restart(x), { class: 'admin', title: '저장된 설정을 다시 읽어 남은 운행을 새로 계획합니다' })),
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
    paint('services', [saved, wanted, live.services, live.config.notices, picked, opened], () => [
      applyLine(saved, async () => { await post('/config/reload'); await reload(); }),
      ...saved.problems.map((p) => el('div', { class: 'card' }, el('div', { class: 'ALERT', textContent: p.where ? `${p.where}: ${p.message}` : p.message }),
        p.file ? el('div', { class: 'actions' }, editButton(saved.editor, p.file, folderOf(p.file) || p.file, `에디터에서 ${folderOf(p.file) || '파일'} 고치기`)) : null)),
      ...list.toSorted((a, b) => !!b.problems.length - !!a.problems.length).map((x) => serviceCard(x, live.services.find((r) => r.id === x.id))), // 고칠 것부터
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
  notifyButton();
  $('virtual').onclick = () => $('clockBox').showModal();
  $('clockClose').onclick = () => $('clockBox').close();
  wireClock(async () => {
    if (!confirm('서비스 관제의 운행을 모두 끝내고, 저장된 설정으로 이 시각부터 다시 시작할까요?\n지난 기록은 DB에 남습니다.')) return;
    const err = await post('/sim/reset', { start: $('start').value });
    $('clockError').textContent = err || '';
    if (!err) $('clockBox').close();
  });
  requestForms($('requests'), false);
  reload = watchScenarios((s, w) => {
    saved = s;
    wanted = w;
    show();
  });
  watch((s, events) => {
    live = s;
    $('virtual').textContent = '가상 시각' + (s.paused ? ', 일시 정지됨' : s.speed === 1 ? '' : `, ${s.speed}배속`);
    showClock(s);
    tellAlerts(s.alerts);
    paint('alerts', s.alerts, () => s.alerts.map((a) => el('div', { class: 'alert' },
      el('b', { textContent: `${t(a.at)} 확인 필요` }), el('div', { textContent: a.message }),
      el('button', { type: 'button', class: 'operate', textContent: '확인함', onclick: () => post(`/alerts/${a.seq}/ack`) }))));
    paint('events', events.map((e) => e.seq), () => eventList(events));
    $('webhook').textContent = s.config.webhook;
    drawCars(s.vehicles);
    show();
  });
}
start().catch(() => { $('net').textContent = '서버와 연결이 끊겼습니다. 화면을 새로 고쳐 주세요.'; });
