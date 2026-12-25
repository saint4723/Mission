// 장애와 이상 상황: 관제 관리자가 원격으로 멈추고 다시 켜고, 현장요원을 보내고, 하던 일을 어떻게 할지 정한다. 관제와 시뮬레이션 화면이 함께 쓴다.
import { WORLD, el, t, stamp, me } from './common.js';
import { post } from './live.js';

const act = async (i, action, body = {}) => post(`/incidents/${i.no}/${action}`, body);

const RUN = { CONTINUE: '계속 (풀리면 이어서 운행)', CANCEL: '결행', REPLACE: '대체편 (다른 차량이 이어서 운행)' };

function dispatch(i) {
  const worker = prompt(`${i.agentId}에 보낼 현장요원의 이름`);
  if (worker?.trim()) act(i, 'dispatch', { worker });
}

/** 이동형 인프라의 장애. 장치마다 따로 다룬다 */
function infraCard(u, now) {
  const f = u.fault, there = f.working && f.dispatchedAt;
  const send = (action, body = {}) => post(`/infra-faults/${f.no}/${action}`, body);
  const button = (when, textContent, onclick) => (when ? el('button', { type: 'button', textContent, onclick }) : null);
  const ask = (action, question) => {
    const text = prompt(question);
    if (text !== null) send(action, { report: text });
  };
  const line = (text) => (text ? el('div', { class: 'soft', textContent: text }) : null);
  return el('div', { class: 'incident' },
    el('div', { class: 'row' }, el('b', { textContent: `이동형 인프라 ${u.name} 장애 (${f.code})` }), el('span', { class: 'soft', textContent: stamp(f.at, now) })),
    line('이 구역에서는 차량이 교통 정보 없이 자기 센서로 주행합니다.'),
    line(f.log ? `진단: ${f.log}` : null),
    line(f.restarting ? '다시 켜는 중' : f.restarted === false ? '원격 재기동 실패' : null),
    line(f.worker ? (f.dispatchedAt ? `${f.worker} 출동 (${t(f.dispatchedAt)})` : `${f.worker} 출동 요청, 장치가 현장 조작을 허용하기를 기다림`) : null),
    line(f.fixed == null ? null : `조치 결과: ${f.fixed ? '고침, 정상 신호를 기다림' : '고치지 못함'}${f.report ? ', ' + f.report : ''}`),
    there && f.workerToken && WORLD === '/api' ? el('div', {}, el('a', { href: '/staff.html#' + f.workerToken, target: '_blank', rel: 'noopener', textContent: '현장요원 화면' }), el('span', { class: 'soft', textContent: ' 이 주소를 현장요원에게 보내 주세요' })) : null,
    me.role === 'VIEWER' ? null : el('div', { class: 'actions' }, button(!f.working && !f.restarting, '원격 재기동', () => send('restart')),
      button(!f.working && !f.restarting, '현장 출동', () => {
        const worker = prompt(`${u.name}에 보낼 현장요원의 이름`);
        if (worker?.trim()) send('dispatch', { worker });
      }),
      button(there, '고침', () => ask('done', '무엇을 조치했습니까? (비워도 됩니다)')), button(there, '고치지 못함', () => ask('exclude', '왜 고치지 못했습니까? (비워도 됩니다)'))));
}


function report(i, action, question) {
  const text = prompt(question);
  if (text !== null) act(i, action, { report: text });
}

/** 지금까지 한 일 */
function done(i) {
  return [
    i.stopAsked ? (i.diagnosis ? `원격 정지함. 진단: ${i.diagnosis}` : '원격 정지를 요청함') : null,
    i.restarting ? '다시 켜는 중' : i.restarted === true ? '원격 재기동 성공' : i.restarted === false ? '원격 재기동 실패' : null,
    i.worker ? (i.dispatchedAt ? `${i.worker} 출동 (${t(i.dispatchedAt)})` : `${i.worker} 출동 요청, 차량의 답을 기다림`) : null,
    i.collecting ? '화물 회수를 지시함' : null,
    i.transferring ? '새 로봇에 옮겨 싣는 중' : null,
    i.returning ? '고치면 화물을 되가져가기로 함' : null,
    i.workDoneAt ? `조치 결과: ${i.excluded ? '운용 제외' : '운용 가능'}${i.report ? ', ' + i.report : ''}` : null,
  ].filter(Boolean);
}

export function incidentCard(i, missions, now) {
  const m = missions.find((x) => x.id === i.missionId);
  const working = i.worker && !i.workDoneAt, there = i.dispatchedAt && !i.workDoneAt;
  const button = (when, textContent, onclick, props = {}) => (when ? el('button', { type: 'button', textContent, onclick, ...props }) : null);
  const run = i.run, choose = (what, text) => button(run, text, () => (what !== 'cancel' || confirm(`${run.name} 운행편을 결행할까요? 타고 있는 승객은 내리고, 기다리는 승객은 다음 운행편으로 옮깁니다.`)) && act(i, 'run-' + what));
  const line = (name, ...buttons) => (buttons.some(Boolean) ? el('div', { class: 'actions' }, el('span', { class: 'soft', textContent: name }), ...buttons) : null);
  return el('div', { class: 'incident' },
    el('div', { class: 'row' }, el('b', { textContent: i.what }), el('span', { class: 'soft', textContent: stamp(i.at, now) })),
    m ? el('div', { textContent: `${m.title}${i.cargo ? ': 화물이 실려 있어 어떻게 할지 정해야 함' : ''}` }) : null,
    run ? el('div', { textContent: `운행편 ${run.name}: 승객 ${run.onboard}명 탑승, 뒤 정류장에서 ${run.ahead}명 기다림, 남은 정류장 ${run.stopsLeft}곳` }) : null,
    run?.choice ? el('div', { class: 'soft', textContent: `처분: ${RUN[run.choice]}` }) : run?.chooseBy ? el('div', { class: 'WARN', textContent: `${t(run.chooseBy)}까지 고르지 않으면 대체편을 냅니다` }) : null,
    ...done(i).map((x) => el('div', { class: 'soft', textContent: x })),
    there && i.workerToken && WORLD === '/api' ? el('div', {}, el('a', { href: '/staff.html#' + i.workerToken, target: '_blank', rel: 'noopener', textContent: '현장요원 화면' }), el('span', { class: 'soft', textContent: ' 이 주소를 현장요원에게 보내 주세요' })) : null,
    ...(me.role === 'VIEWER' ? [] : [
      line('차량', button(!i.stopAsked, '원격 정지', () => act(i, 'stop')), button(!i.restarting && !there, '원격 재기동', () => act(i, 'restart')), button(!working, '현장 출동', () => dispatch(i)),
        button((i.stopAsked && i.type !== 'fault' || i.excluded || i.type === 'orderHold') && !working, i.excluded ? '운용 재개' : i.type === 'orderHold' ? '출발 보류 풀기' : '운행 재개', () => act(i, 'resolve'))),
      line('화물', button(i.cargo && !i.returning && !i.collecting, '고치면 되가져가기', () => act(i, 'return')), button(i.cargo && i.dispatchedAt && !i.collecting, '현장에서 회수', () => act(i, 'collect')),
        button(i.movable && i.dispatchedAt && !i.collecting, '다른 로봇에 옮겨 싣기', () => act(i, 'transfer'))),
      line('운행편', choose('continue', '계속'), choose('cancel', '결행'), choose('replace', '대체편')),
      line('승객 안내', button(i.riding, '차 안에서 기다리기', () => act(i, 'stay')), button(i.riding, '안전한 곳에 내리기', () => act(i, 'leave'))),
      line('인계', button(i.handover, '사람이 확인해 끝내기', () => confirm('사람이 확인했습니까? 장치가 알려 주지 않아도 끝난 것으로 합니다.') && act(i, 'settle'))),
      line('현장 결과', button(i.collecting, '화물 꺼냄', () => act(i, 'taken')), button(there, '운용 가능', () => report(i, 'done', '무엇을 조치했습니까? (비워도 됩니다)')), button(there, '운용 제외', () => report(i, 'exclude', '왜 뺍니까? (비워도 됩니다)'))),
    ]));
}

export const incidentList = (s) => {
  const broken = s.infra.filter((u) => u.fault), n = s.incidents.length + broken.length;
  return n ? [el('b', { class: 'ALERT', textContent: `처리 중인 장애와 이상 상황 ${n}건` }), ...s.incidents.map((i) => incidentCard(i, s.missions, s.now)), ...broken.map((u) => infraCard(u, s.now))] : [];
};
/** 바뀌었을 때만 다시 그리려고 견주는 값 */
export const incidentKey = (s) => [s.incidents, s.infra, s.incidents.map((i) => s.missions.find((m) => m.id === i.missionId)?.title)];
