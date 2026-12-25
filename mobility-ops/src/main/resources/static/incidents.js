// 장애와 이상 상황: 관제 관리자가 원격으로 멈추고 다시 켜고, 현장요원을 보내고, 하던 일을 어떻게 할지 정한다. 관제와 시뮬레이션 화면이 함께 쓴다.
import { WORLD, el, t, stamp, me } from './common.js';
import { post } from './live.js';

const act = async (i, action, body = {}) => post(`/incidents/${i.no}/${action}`, body);

function dispatch(i) {
  const worker = prompt(`${i.agentId}에 보낼 현장요원의 이름`);
  if (worker?.trim()) act(i, 'dispatch', { worker });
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
  const line = (name, ...buttons) => (buttons.some(Boolean) ? el('div', { class: 'actions' }, el('span', { class: 'soft', textContent: name }), ...buttons) : null);
  return el('div', { class: 'incident' },
    el('div', { class: 'row' }, el('b', { textContent: i.what }), el('span', { class: 'soft', textContent: stamp(i.at, now) })),
    m ? el('div', { textContent: `${m.title}${i.cargo ? ': 화물이 실려 있어 어떻게 할지 정해야 함' : ''}` }) : null,
    ...done(i).map((x) => el('div', { class: 'soft', textContent: x })),
    there && i.workerToken && WORLD === '/api' ? el('div', {}, el('a', { href: '/staff.html#' + i.workerToken, target: '_blank', rel: 'noopener', textContent: '현장요원 화면' }), el('span', { class: 'soft', textContent: ' 이 주소를 현장요원에게 보내 주세요' })) : null,
    ...(me.role === 'VIEWER' ? [] : [
      line('차량', button(!i.stopAsked, '원격 정지', () => act(i, 'stop')), button(!i.restarting && !there, '원격 재기동', () => act(i, 'restart')), button(!working, '현장 출동', () => dispatch(i)),
        button((i.stopAsked && i.type !== 'fault' || i.excluded) && !working, i.excluded ? '운용 재개' : '운행 재개', () => act(i, 'resolve'))),
      line('화물', button(i.cargo && !i.returning && !i.collecting, '고치면 되가져가기', () => act(i, 'return')), button(i.cargo && i.dispatchedAt && !i.collecting, '현장에서 회수', () => act(i, 'collect')),
        button(i.movable && i.dispatchedAt && !i.collecting, '다른 로봇에 옮겨 싣기', () => act(i, 'transfer'))),
      line('승객 안내', button(i.riding, '차 안에서 기다리기', () => act(i, 'stay')), button(i.riding, '안전한 곳에 내리기', () => act(i, 'leave'))),
      line('인계', button(i.handover, '사람이 확인해 끝내기', () => confirm('사람이 확인했습니까? 장치가 알려 주지 않아도 끝난 것으로 합니다.') && act(i, 'settle'))),
      line('현장 결과', button(i.collecting, '화물 꺼냄', () => act(i, 'taken')), button(there, '운용 가능', () => report(i, 'done', '무엇을 조치했습니까? (비워도 됩니다)')), button(there, '운용 제외', () => report(i, 'exclude', '왜 뺍니까? (비워도 됩니다)'))),
    ]));
}

export const incidentList = (s) => (s.incidents.length ? [el('b', { class: 'ALERT', textContent: `처리 중인 장애와 이상 상황 ${s.incidents.length}건` }), ...s.incidents.map((i) => incidentCard(i, s.missions, s.now))] : []);
/** 바뀌었을 때만 다시 그리려고 견주는 값 */
export const incidentKey = (s) => [s.incidents, s.incidents.map((i) => s.missions.find((m) => m.id === i.missionId)?.title)];
