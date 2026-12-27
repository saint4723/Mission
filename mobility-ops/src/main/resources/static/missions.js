// 임무, 배송, 호출 카드와 요청 목록
import { SERVICE, STATE, TRIP, RESULT, RESULT_STATE, TEMPERATURE, METHOD, FINAL, WORLD, el, t, stamp, me } from './common.js';
import { post } from './live.js';
import { near } from './places.js';
import { showLine, choosePoint, lockerAt } from './map.js';

const chosen = new Set(); // 바꾸려고 펼친 운행편
const steps = new Set(); // 단계를 모두 펼쳐 본 요청. 새로 그려도 펼친 채로 둔다
const isDone = (x) => x.state === 'COMPLETED';
const isNow = (x) => x.state === 'RUNNING' || x.state === 'ASSIGNED';

/** 요청을 맡은 차량 */
const agentsOf = (m) => [...new Set(m.tasks.map((x) => x.agentId).filter(Boolean))];

/** 어디에서 어디로 가는 요청인지 */
function way(m) {
  const r = m.delivery || m.call;
  const from = r.pickupName && r.pickupName !== '픽업지' ? r.pickupName : near(r.pickup), to = near(r.destination);
  return from || to ? `${from ?? '이름 없는 곳'} → ${to ?? '이름 없는 곳'}` : '';
}

/** 단계마다 한 칸인 진행 막대 */
function bar(m) {
  const done = m.tasks.filter(isDone).length;
  return el('div', { class: 'steps', role: 'img', ariaLabel: `${m.tasks.length}단계 중 ${done}단계 마침` }, ...m.tasks.map((x) => el('i', { class: 't-' + x.state, title: x.title })));
}

/** 언제 받은 어떤 요청이고 어디까지 했는지. 카드마다 들어간다 */
function flow(m, services) {
  const service = services.find((s) => s.id === m.serviceId)?.title;
  const mark = (x) => (isDone(x) ? '마침' : isNow(x) ? '하는 중' : x.state === 'WAITING' ? '' : '그만둠');
  const where = way(m);
  const all = el('details', { class: 'all', open: steps.has(m.id), ontoggle: (e) => (e.target.open ? steps.add(m.id) : steps.delete(m.id)) },
    el('summary', { textContent: `${m.tasks.length}단계 중 ${m.tasks.filter(isDone).length}단계 마침` }),
    el('ol', {}, ...m.tasks.map((x) => el('li', { class: 't-' + x.state }, x.title, ' ', el('span', { class: 'soft', textContent: [x.agentId, mark(x)].filter(Boolean).join(', ') })))));
  return [el('div', { class: 'soft', textContent: `${t(m.requestedAt)} 받음${service ? ', ' + service : ''}` }), where ? el('div', { textContent: where }) : null, bar(m), all];
}

function missionActions(m, what) {
  const track = m.track && WORLD === '/api' ? el('a', { href: '/track.html#' + m.track, target: '_blank', rel: 'noopener', textContent: '고객 화면' }) : null;
  const trial = WORLD !== '/api' && m.track && !FINAL.includes(m.state) && me.role !== 'VIEWER' ? [...(m.delivery && !m.delivery.loaded ? [['sender-absent', '보내는 사람이 나오지 않음']] : []), ['forgets', '옮기지 않고 마쳤다고 알림'], ['leaves-open', '문을 덜 닫음'], ...(m.relay?.run ? [['staff-absent', '현장요원이 싣거나 꺼내지 않음'], ['staff-forgets', '현장요원이 옮기지 않고 마쳤다고 알림']] : [])]
    .map(([k, text]) => el('button', { type: 'button', textContent: text, title: '사람이 이렇게 하는 상황을 시험합니다', onclick: () => post(`/missions/${encodeURIComponent(m.id)}/${k}`) })) : [];
  const find = m.line ? el('button', { type: 'button', textContent: '지도에서 보기', onclick: () => showLine(m) }) : null;
  if (FINAL.includes(m.state)) return track && el('div', { class: 'actions' }, track);
  const go = (action) => post(`/missions/${encodeURIComponent(m.id)}/${action}`);
  return el('div', { class: 'actions' }, me.role === 'VIEWER' ? null : m.held ? el('button', { type: 'button', textContent: '재개', onclick: () => go('resume') }) : el('button', { type: 'button', textContent: '보류', onclick: () => go('hold') }),
    me.role !== 'VIEWER' && m.contacts?.some((c) => c.waitUntil) ? el('button', { type: 'button', textContent: '더 기다리기', onclick: () => go('extend') }) : null,
    me.role !== 'VIEWER' && m.lockerStuck ? el('button', { type: 'button', textContent: '보관함 확인함', title: '현장에서 물품이 옮겨지고 칸이 닫힌 것을 확인했을 때', onclick: () => confirm(`${m.title}: 보관함의 인계가 끝난 것을 확인했나요?`) && go('locker-settle') }) : null,
    ...rideButtons(m, go),
    ...changeButtons(m),
    me.role === 'VIEWER' || (m.call?.onboard && !m.changes.includes('destination')) || m.call?.stranded || m.call?.result || m.relay?.ridingIn || m.relay?.trouble ? null : el('button', { type: 'button', textContent: m.call?.onboard ? '가까운 곳에 내려 주기' : `${what} 취소`, onclick: () => confirm(m.call?.onboard ? `'${m.title}' 승객을 가까운 안전한 곳에 내려 주고 끝낼까요?` : `'${m.title}' ${what === '임무' ? '임무를' : '요청을'} 취소할까요? 되돌릴 수 없습니다.`) && go('cancel') }), find, track, ...trial);
}

/** 노선 운행편에 싣고 내리는 일: 현장요원이 마쳤다고 알리기, 물품이 어디 있는지 확인해 정하기 */
function rideButtons(m, go) {
  if (me.role === 'VIEWER' || !m.relay) return [];
  const button = (action, text, title) => el('button', { type: 'button', textContent: text, title, onclick: () => confirm(`${m.title}: ${title}`) && go(action) });
  return [m.relay.staffWork ? button('staff-done', '현장요원이 마침', '현장요원이 물품을 싣거나 꺼냈다고 알릴까요?') : null, ...(!m.relay.trouble ? [] : [
    button('ride-aboard', 'PBV에 실려 있음', '물품이 PBV에 실려 있는 것으로 하고, 다음에 서는 거점에서 내릴까요?'),
    m.relay.method === 'robotBoarding' ? null : button('ride-origin', '보내는 거점에 있음', '물품이 보내는 거점에 있는 것으로 하고, 다음 운행편에 실을까요?'),
    button('ride-arrived', '받는 거점에 있음', '물품이 받는 거점에 있는 것으로 하고 이어서 배송할까요?'),
    button('ride-recovered', '회수함', '현장요원이 물품을 회수한 것으로 하고 배송을 끝낼까요?'),
  ])].filter(Boolean);
}

const CHANGE = { via: '경유지 더하기' };
/** 진행 중인 요청의 접점을 지도에서 다시 고른다 */
const changeButtons = (m) => (me.role === 'VIEWER' ? [] : (m.changes ?? []).map((what) => {
  const text = CHANGE[what] ?? (what === 'pickup' ? (m.call ? '탑승지 바꾸기' : '픽업지 바꾸기') : m.call ? '하차지 바꾸기' : '수령지 바꾸기');
  return el('button', { type: 'button', textContent: text, title: '누른 뒤 지도에서 새 자리를 고릅니다', onclick: async (e) => {
    e.target.textContent = '지도를 누르세요 (Esc로 취소)';
    const at = await choosePoint();
    e.target.textContent = text;
    if (!at) return;
    const box = m.call || m.relay ? null : lockerAt(m.serviceId, at); // 지도에서 보관함을 누르면 그 보관함으로 바꾼다
    if (confirm(`${m.title}: ${text}. ${box ? `${box.name}(으)로` : '고른 자리로'} 할까요?`)) await post(`/missions/${encodeURIComponent(m.id)}/change`, box ? { what, locker: box.id } : { what, at });
  } });
}));

const ORDER = { REQUESTED: '가맹점의 답을 기다림', ACCEPTED: '준비 중', REJECTED: '받지 않음', CANCELLED: '취소' };
/** 가맹점에 낸 주문. 전화로 들은 답은 운영자가 대신 넣는다 */
const orderList = (m) => (!m.delivery.orders.length ? null : el('ul', { class: 'contacts' }, ...m.delivery.orders.map((o) => {
  const answer = (what, body) => post(`/missions/${encodeURIComponent(m.id)}/orders/${o.no}/${what}`, body);
  const can = o.state === 'REQUESTED' && !FINAL.includes(m.state) && me.role !== 'VIEWER';
  return el('li', { class: o.state === 'REQUESTED' && !FINAL.includes(m.state) ? 'WARN' : 'soft' }, `${o.store}: ${o.items}. ${o.loaded ? '실었음' : ORDER[o.state]}${o.reason ? ` (${o.reason})` : ''}${o.readyAt && !o.loaded && o.state === 'ACCEPTED' ? `, ${t(o.readyAt)} 준비 끝` : ''}`,
    can ? el('div', { class: 'actions' }, el('button', { type: 'button', textContent: '주문 받음', title: '가맹점이 전화로 받겠다고 했을 때', onclick: () => {
      const min = prompt('조리 시간(분)', o.cookMin);
      if (min !== null) answer('accept', { cookMin: Number(min) });
    } }), el('button', { type: 'button', textContent: '주문 거절', onclick: () => {
      const reason = prompt('받지 않는 까닭', '재료 소진');
      if (reason !== null) answer('reject', { reason });
    } })) : null);
})));

const PRIORITY = { 1: '긴급', 5: '보통', 9: '낮음' };
const priorityText = (p) => PRIORITY[p] ?? `${p}등급`;
/** 차량을 기다리는 차례. 기다리는 동안에만 바꿀 수 있다 */
function priorityRow(m) {
  const d = m.delivery;
  if (FINAL.includes(m.state) || (!d.waiting && d.priority === 5)) return null;
  const raised = d.level < d.priority ? el('span', { class: 'soft', textContent: `오래 기다려 ${d.level}등급으로 올라감` }) : null;
  if (!d.waiting || me.role === 'VIEWER') return el('div', { class: d.priority === 1 ? 'WARN' : 'soft' }, `우선순위 ${priorityText(d.priority)} `, raised);
  // 화면이 매초 새로 그려져도 고르는 중에 닫히지 않게 단추로 둔다
  return el('div', { class: 'actions priority', title: '차량이 모자라면 높은 요청부터 받습니다' }, '우선순위', ...[...new Set([1, 5, 9, d.priority])].sort((a, b) => a - b).map((p) => el('button', {
    type: 'button', ariaPressed: String(p === d.priority), textContent: priorityText(p), onclick: () => post(`/missions/${encodeURIComponent(m.id)}/priority`, { priority: p }),
  })), raised);
}

const PHASE = { WAITING: '아직 도착 전', ARRIVED: '확인 기다림', OPENING: '문 여는 중', OPEN: '문 열림, 옮기는 중', DECLARED: '마쳤다고 알림, 대조 중', CONFIRMED: '인계 확정, 문 닫는 중', DONE: '인계 끝' };

/** 사람과 만나는 곳마다 어디까지 했는지. 현장요원과 거점 직원의 코드는 여기서 알려 준다 */
function contactList(m) {
  if (FINAL.includes(m.state) || !m.contacts?.length) return null;
  return el('ul', { class: 'contacts' }, ...m.contacts.map((c) => el('li', { class: c.escalated && c.phase !== 'DONE' ? 'ALERT' : 'soft' },
    `${c.who}: ${PHASE[c.phase]}${c.phase === 'DECLARED' && c.observed === false ? ' (감지되지 않음)' : ''}`, c.waitUntil ? `, ${t(c.waitUntil)}까지 기다림` : '', c.code && c.phase !== 'DONE' ? `, 코드 ${c.code}` : '')));
}

function deliveryCard(m, services) {
  const d = m.delivery;
  const now = m.tasks.find((x) => x.state === 'RUNNING' || x.state === 'ASSIGNED') || m.tasks.find((x) => x.state === 'WAITING');
  const agent = m.tasks[0].agentId;
  const late = (d.result ? d.finishedAt : d.eta) > d.deadline && !['FAILED', 'RECOVERED'].includes(d.result);
  const when = d.result ? `, ${t(d.finishedAt)} ${RESULT[d.result]}` : d.eta && agent ? `, 도착 예상 ${t(d.eta)}` : '';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: m.title }),
      FINAL.includes(m.state) && m.state !== 'CANCELLED' ? el('span', { class: 'state s-' + RESULT_STATE[d.result], textContent: RESULT[d.result] }) : el('span', { class: 'state s-' + m.state, textContent: agent || m.state !== 'PLANNED' ? STATE[m.state] : d.orders[0]?.state === 'REQUESTED' ? '가맹점 답 기다림' : d.pbv ? 'PBV 기다림' : '로봇 기다림' })),
    ...flow(m, services),
    el('div', { class: 'soft', textContent: `${d.weightKg}kg, ${d.size}, ${TEMPERATURE[d.temperature]}, ${METHOD[d.handoverMethod]} 인증${d.compartment ? `, ${d.compartment}번 구획` : ''}` }),
    el('div', { class: late ? 'WARN' : 'soft', textContent: `기한 ${t(d.deadline)}${when}` }),
    priorityRow(m),
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    ...d.cells.map((c) => el('div', { class: 'soft', textContent: `${c.use}: ${c.place}, ${c.full ? '물품 있음' : '비워 둠'}${c.keepUntil ? `, ${stamp(c.keepUntil)}까지 보관` : ''}` })),
    orderList(m),
    FINAL.includes(m.state) || !agent ? null : el('div', { textContent: `${agent}: ${now ? now.title : ''}` }),
    contactList(m),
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

function relayCard(m, services) {
  const d = m.delivery;
  const final = FINAL.includes(m.state);
  const working = m.relay.agents.map((a) => {
    const mine = m.tasks.filter((x) => x.agentId === a);
    const now = mine.find((x) => x.state === 'RUNNING' || x.state === 'ASSIGNED');
    const next = mine.find((x) => x.state === 'WAITING');
    return `${a}: ${now ? now.title : next ? `다음 일 기다림 (${next.title})` : '맡은 일을 마침'}`;
  });
  const late = (d.result ? d.finishedAt : d.eta) > d.deadline && !['FAILED', 'RECOVERED'].includes(d.result);
  const when = d.result ? `, ${t(d.finishedAt)} ${RESULT[d.result]}` : d.eta && m.relay.agents.length ? `, 도착 예상 ${t(d.eta)}` : '';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: m.title }),
      final && m.state !== 'CANCELLED' ? el('span', { class: 'state s-' + RESULT_STATE[d.result], textContent: RESULT[d.result] })
        : el('span', { class: 'state s-' + m.state, textContent: m.state === 'PLANNED' ? '차량 기다림' : STATE[m.state] })),
    el('div', { textContent: `${m.relay.methodName}: ${m.relay.hubs.join(', ')}` }),
    m.relay.run ? el('div', { textContent: `간선: ${m.relay.run}` }) : null,
    m.relay.trouble && !final ? el('div', { class: 'ALERT', textContent: `${m.relay.trouble}. 물품이 있는 곳을 확인해 정해 주세요.` }) : null,
    ...flow(m, services),
    el('div', { class: 'soft', textContent: `${d.weightKg}kg, ${d.size}, ${TEMPERATURE[d.temperature]}, ${METHOD[d.handoverMethod]} 인증` }),
    el('div', { class: late ? 'WARN' : 'soft', textContent: `기한 ${t(d.deadline)}${when}` }),
    priorityRow(m),
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    final ? null : el('div', { textContent: parcelWhere(m) }),
    ...(final ? [] : working.map((x) => el('div', { class: 'soft', textContent: x }))),
    m.relay.ridingIn && !final ? el('div', { class: 'soft', textContent: '로봇이 PBV에서 내린 뒤에 취소할 수 있습니다.' }) : null,
    contactList(m),
    missionActions(m, '배송'));
}

function callCard(m, services) {
  const c = m.call;
  const now = m.tasks.find((x) => x.state === 'RUNNING' || x.state === 'ASSIGNED') || m.tasks.find((x) => x.state === 'WAITING');
  const agent = m.tasks[0].agentId;
  const final = FINAL.includes(m.state);
  const moved = [c.pickupMovedM ? `탑승지를 ${c.pickupMovedM}m` : '', c.dropoffMovedM ? `하차지를 ${c.dropoffMovedM}m` : ''].filter(Boolean).join(', ');
  const late = !c.boardedAt && c.eta && new Date(c.eta) - new Date(c.deadline) > 60000;
  const when = c.boardedAt ? `${t(c.boardedAt)} 탑승` + (c.result === 'DELIVERED' ? `, ${t(c.finishedAt)} 하차` : c.eta ? `, 하차 예상 ${t(c.eta)}` : '')
    : `${c.reserved ? '예약 ' : '탑승 예정 '}${t(c.deadline)}` + (c.eta ? `, 도착 예상 ${t(c.eta)}` : '');
  const state = !final ? (agent ? STATE[m.state] : c.reserved && m.state === 'PLANNED' ? '예약됨' : m.state === 'PLANNED' ? '차량 기다림' : STATE[m.state])
    : c.result === 'NO_SHOW' ? '미탑승' : c.result === 'ALIGHTED' ? '중간에 하차' : m.state === 'COMPLETED' ? '운행 완료' : m.state === 'CANCELLED' ? '취소' : '운행 실패';
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: `${m.title} (${c.passengers}명)` }), el('span', { class: 'state s-' + m.state, textContent: state })),
    ...flow(m, services),
    el('div', { class: late ? 'WARN' : 'soft', textContent: when }),
    c.onHold && !final ? el('div', { class: 'WARN', textContent: '보낼 차량이 없어 고객이 기다리는 중' }) : null,
    c.assist && !final ? el('div', { class: 'soft', textContent: c.assist === 'WHEELCHAIR' ? '휠체어로 탐. 타고 내릴 때 3분 더 기다림' : '타고 내릴 때 3분 더 기다림' }) : null,
    c.endEarly && !final ? el('div', { class: 'soft', textContent: '취소해 가까운 곳에 내려 주는 중' }) : null,
    c.stranded && !final ? el('div', { class: 'WARN', textContent: '승객이 고장 난 차량에서 기다리는 중' }) : null,
    moved && !final ? el('div', { class: 'soft', textContent: `설 수 있는 승차점으로 ${moved} 옮김` }) : null,
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    final || !agent ? null : el('div', { textContent: `${agent}: ${now ? now.title : ''}` }),
    contactList(m),
    missionActions(m, '호출'));
}

const requestCard = (m, services) => (m.call ? callCard(m, services) : m.relay ? relayCard(m, services) : deliveryCard(m, services));

/** 요청의 상태를 나타내는 말과 색 */
function stateOf(m) {
  const r = m.call || m.delivery;
  if (m.state === 'CANCELLED') return ['CANCELLED', STATE.CANCELLED];
  if (r.result) return r.result === 'NO_SHOW' ? ['HELD', m.call ? '미탑승' : RESULT.NO_SHOW] : [RESULT_STATE[r.result], m.call ? ({ DELIVERED: '운행 완료', ALIGHTED: '중간에 하차' }[r.result] ?? '운행 실패') : RESULT[r.result]];
  if (FINAL.includes(m.state)) return [m.state, STATE[m.state]];
  if (m.state !== 'PLANNED' && m.state !== 'CREATED') return [m.state, STATE[m.state]];
  return ['PLANNED', m.call?.reserved ? `${t(m.call.deadline)} 예약` : m.tasks.some((x) => x.agentId) ? STATE.PLANNED : '차량 기다림'];
}

/** 어떤 요청이 들어와 어느 서비스가 어느 차량으로 어디까지 했는지 한 건씩. open(임무)은 눌렀을 때 부른다 */
export function requestRows(missions, services, open) {
  return missions.map((m) => {
    const service = services.find((s) => s.id === m.serviceId);
    const [tone, word] = stateOf(m), ended = (m.call || m.delivery).result || FINAL.includes(m.state);
    const doing = ended ? '' : m.tasks.filter(isNow).map((x) => `${x.agentId ? x.agentId + ' ' : ''}${x.title}`).join(', ');
    return el('button', { type: 'button', class: 'card incoming', onclick: () => open(m) },
      el('span', { class: 'row' }, el('b', { textContent: `${t(m.requestedAt)} ${m.title}${m.delivery?.priority === 1 ? ' (긴급)' : ''}` }), el('span', { class: 'state s-' + tone, textContent: word })),
      el('span', { class: 'soft', textContent: [SERVICE[service?.type], service?.title].filter(Boolean).join(', ') }),
      way(m) ? el('span', { textContent: way(m) }) : null,
      bar(m),
      el('span', { class: doing ? '' : 'soft', textContent: doing || (agentsOf(m).length ? `차량 ${agentsOf(m).join(', ')}` : ended ? '' : '아직 차량을 정하지 않음') }));
  });
}

/** 진행 중인 임무를 먼저, 끝난 배송과 호출은 최근 10건만 보여 준다. services의 이름을 카드에 적는다 */
export function missionList(all, services = [], vehicles = []) {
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
    ...live.map((m) => requestCard(m, services)),
    ...routes.map((m) => missionCard(m, vehicles)),
    ...(done.length ? [el('h2', { textContent: '끝난 요청' }), el('div', { class: 'soft', textContent: summary })] : []),
    ...done.slice(0, 10).map((m) => requestCard(m, services)),
  ];
}

/** 운행편 하나를 바꾸는 단추들 */
function runActions(x, vehicles) {
  const stands = x.state === 'RUNNING' && x.stop?.endsWith('정차');
  const button = (textContent, onclick, title = '') => el('button', { type: 'button', textContent, onclick, title });
  return el('div', { class: 'actions' },
    button('결행', () => {
      const reason = prompt(`${t(x.departure)} ${x.name} 운행편을 결행합니다. 예약 승객 ${x.sold}명은 다음 운행편으로 옮깁니다. 까닭을 넣어 주세요.`);
      if (reason?.trim()) post('/runs/cancel', { key: x.key, reason });
    }),
    x.state === 'PLANNED' ? button('차량 교체', () => {
      const agentId = askVehicle('이 운행편을 대신 맡을 차량', vehicles);
      if (agentId) post('/runs/vehicle', { key: x.key, agentId });
    }) : null,
    x.agentId && x.state === 'RUNNING' ? button('출발 보류', () => {
      const reason = prompt(`${x.agentId}를 다음 정류장에서 떠나보내지 않습니다. 까닭을 넣어 주세요.`);
      if (reason?.trim()) post(`/vehicles/${encodeURIComponent(x.agentId)}/hold`, { reason });
    }, '풀 때까지 다음 출발 시각에 떠나지 않습니다') : null,
    stands ? button('승차 번호 확인', () => {
      const code = prompt(`${x.agentId}에 타거나 내리는 승객의 승차 번호`);
      if (code?.trim()) post('/boarding', { agentId: x.agentId, code });
    }, '차량의 단말을 쓸 수 없을 때 대신 넣습니다. 결과는 기록에 나옵니다') : null);
}

/** 쉬고 있는 승객용 차량을 보여 주고 하나를 받는다 */
function askVehicle(what, vehicles) {
  const free = vehicles.filter((v) => v.seats > 0 && !v.missionId && v.mode === 'IDLE').map((v) => v.id);
  return prompt(`${what}의 이름을 넣어 주세요. ${free.length ? `지금 쉬는 차량: ${free.join(', ')}` : '지금 쉬는 차량이 없습니다.'}`, free[0] ?? '')?.trim();
}

function addRun(m, vehicles) {
  const time = prompt('임시편의 첫 정류장 출발 시각 (예: 07:20)');
  if (!time?.trim()) return;
  const agentId = askVehicle('투입할 차량', vehicles);
  if (agentId) post('/runs/add', { serviceId: m.serviceId, time: time.trim().padStart(5, '0'), agentId });
}

function missionCard(m, vehicles) {
  const done = m.trips.filter((x) => x.state === 'COMPLETED').length;
  const change = me.role !== 'VIEWER' && !FINAL.includes(m.state);
  const rows = m.trips.flatMap((x) => {
    const late = x.actualDeparture ? Math.floor((new Date(x.actualDeparture) - new Date(x.departure)) / 60000) : 0;
    const can = change && x.key && (x.state === 'PLANNED' || x.state === 'RUNNING');
    const more = can ? el('tr', { class: 'run-actions', hidden: !chosen.has(x.key) }, el('td', { colSpan: 6 }, x.stop ? el('div', { class: 'soft', textContent: `${x.stop}, 예약 승객 ${x.onboard}명 탑승 중` }) : null, runActions(x, vehicles))) : null;
    const name = can ? el('button', { type: 'button', textContent: x.name, title: '운행편 바꾸기', ariaExpanded: String(chosen.has(x.key)), onclick: (e) => {
      if (!chosen.delete(x.key)) chosen.add(x.key);
      more.hidden = !chosen.has(x.key);
      e.currentTarget.setAttribute('aria-expanded', String(!more.hidden));
    } }) : x.name;
    return [el('tr', {}, el('td', {}, name), el('td', { textContent: t(x.departure) }),
      el('td', { textContent: x.actualDeparture ? t(x.actualDeparture) + (late > 0 ? ` (+${late}분)` : '') : '', className: late > 3 ? 'WARN' : '' }),
      el('td', { textContent: x.agentId || '' }), el('td', { textContent: x.key ? `${x.sold}/${x.capacity}${x.waiting ? ` (대기 ${x.waiting})` : ''}` : '' }), el('td', { textContent: TRIP[x.state], className: 'state s-' + x.state })), more].filter(Boolean);
  });
  return el('div', { class: 'card' },
    el('div', { class: 'row' }, el('b', { textContent: m.title }), el('span', { class: 'state s-' + m.state, textContent: STATE[m.state] })),
    el('div', { class: 'soft', textContent: `${t(m.startAt)} 첫차, ${m.trips.length}회 중 ${done}회 완료` }),
    m.warning ? el('div', { class: 'WARN', textContent: m.warning }) : null,
    missionActions(m, '임무'),
    change ? el('div', { class: 'actions' }, el('button', { type: 'button', textContent: '임시편 추가', onclick: () => addRun(m, vehicles) })) : null,
    el('table', {}, el('thead', {}, el('tr', {}, ...['운행편', '예정', '출발', '차량', '좌석', '상태'].map((h) => el('th', { textContent: h })))), el('tbody', {}, ...rows)));
}

/** 기록을 새것부터 */
/** @param crossings 기록의 종류마다 기관 사이를 건너는 메시지. 주면 기록마다 함께 보인다 */
export const eventList = (events, now, crossings) => [...events].reverse().map((e) => el('li', {}, el('time', { textContent: stamp(e.at, now) }), el('span', { class: e.level, textContent: e.message + (e.actor ? ` (${e.actor})` : '') }),
  ...(crossings?.[e.type] ?? []).map((c) => el('div', { class: 'crossing' }, el('b', { textContent: `${c.from} → ${c.to}` }), ` ${c.name}`))));
