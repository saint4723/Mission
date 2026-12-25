// 배송, 호출, 연계 배송 요청 넣기. 시뮬레이션 화면에만 나온다.
import { $, el, TEMPERATURE, METHOD } from './common.js';
import { map } from './map.js';
import { post } from './live.js';

const FORMS = `
<details id="seat" class="operate" hidden>
  <summary>노선 좌석 예약 넣기</summary>
  <form id="seatForm" class="request">
    <label id="seatSvcRow">서비스 <select id="seatSvc"></select></label>
    <label>예약 수 <input id="seatCount" type="number" min="1" max="50" value="5" required></label>
    <div class="soft">앞으로 두 시간 안의 운행편에 아무 정류장이나 골라 넣습니다. 만석이면 대기에 오릅니다.</div>
    <div id="seatError" class="ALERT" role="alert"></div>
    <div class="actions"><button type="submit">무작위 예약</button></div>
  </form>
</details>
<details id="call" class="operate" hidden>
  <summary>차량 호출 넣기</summary>
  <form id="callForm" class="request">
    <label id="callSvcRow">서비스 <select id="callSvc"></select></label>
    <div class="row"><span>탑승지 <span id="fromText" class="soft"></span></span><button id="pickFrom" type="button"></button></div>
    <div class="row"><span>하차지 <span id="toText" class="soft"></span></span><button id="pickTo" type="button"></button></div>
    <label>탑승 인원 <input id="passengers" type="number" min="1" value="1" required></label>
    <label>타고 내릴 때 <select id="assist"><option value="">도움이 필요 없음</option><option value="TIME">시간이 더 필요함</option><option value="WHEELCHAIR">휠체어로 탐</option></select></label>
    <label id="bookRow">예약 시각 <input id="bookAt" type="datetime-local" title="비워 두면 바로 부릅니다"></label>
    <div id="bookHint" class="soft">예약 시각을 비워 두면 바로 부릅니다.</div>
    <label class="check"><input id="noPassenger" type="checkbox"> 승객이 나오지 않는 상황 시험</label>
    <label class="check"><input id="hold" type="checkbox"> 보낼 차량이 없으면 날 때까지 기다리기</label>
    <div id="callError" class="ALERT" role="alert"></div>
    <div class="actions"><button type="submit">호출하기</button><button id="callRandom" type="button">무작위 호출</button></div>
  </form>
</details>
<details id="order" class="operate" hidden>
  <summary>배송 요청 넣기</summary>
  <form id="delivery" class="request">
    <label id="svcRow">서비스 <select id="svc"></select></label>
    <label id="hubRow">픽업 <select id="hub"></select></label>
    <div id="srcRow" class="row" hidden><span>픽업지 <span id="srcText" class="soft"></span></span><button id="pickSrc" type="button"></button></div>
    <div id="orderRow" hidden><label>주문 내용 <input id="items" maxlength="300" value="시험 주문"></label><label class="check"><input id="accepts" type="checkbox" checked> 가맹점이 20초 뒤에 저절로 받아들임</label></div>
    <label id="toLockerRow">받는 곳 <select id="toLocker"></select></label>
    <div id="destRow" class="row"><span>수령지 <span id="destText" class="soft"></span></span><button id="pickDest" type="button"></button></div>
    <div class="pair">
      <label>무게(kg) <input id="weight" type="number" min="0.1" step="0.1" value="2" required></label>
      <label>기한(분) <input id="deadline" type="number" min="1" max="1440" value="60" required></label>
    </div>
    <div class="pair">
      <label>크기 <select id="size"></select></label>
      <label>온도 <select id="temperature"></select></label>
    </div>
    <label>수령 인증 <select id="method"></select></label>
    <label class="check"><input id="noRecipient" type="checkbox"> 수령인이 나오지 않는 상황 시험</label>
    <div id="orderError" class="ALERT" role="alert"></div>
    <div class="actions"><button type="submit">요청 넣기</button><button id="random" type="button">무작위 요청</button></div>
  </form>
</details>
<details id="relay" class="operate" hidden>
  <summary>연계 배송 요청 넣기</summary>
  <form id="relayForm" class="request">
    <label id="relaySvcRow">서비스 <select id="relaySvc"></select></label>
    <div class="row"><span>픽업지 <span id="relayFromText" class="soft"></span></span><button id="pickRelayFrom" type="button"></button></div>
    <div class="row"><span>수령지 <span id="relayToText" class="soft"></span></span><button id="pickRelayTo" type="button"></button></div>
    <label>환적 방식 <select id="relayMethod"></select></label>
    <div class="pair">
      <label>무게(kg) <input id="relayWeight" type="number" min="0.1" step="0.1" value="2" required></label>
      <label>기한(분) <input id="relayDeadline" type="number" min="1" max="1440" value="90" required></label>
    </div>
    <div class="pair">
      <label>크기 <select id="relaySize"></select></label>
      <label>온도 <select id="relayTemperature"></select></label>
    </div>
    <label>수령 인증 <select id="relayHandover"></select></label>
    <label class="check"><input id="relayNoRecipient" type="checkbox"> 수령인이 나오지 않는 상황 시험</label>
    <div id="relayError" class="ALERT" role="alert"></div>
    <div class="actions"><button type="submit">요청 넣기</button><button id="relayRandom" type="button">무작위 요청</button></div>
  </form>
</details>`;

let services = { deliveries: [], calls: [], relays: [] };

function options(id, list, label = (x) => x) {
  const before = $(id).value;
  $(id).replaceChildren(...list.map((v) => el('option', { value: v.id ?? v, textContent: v.name ?? v.title ?? label(v) })));
  if ([...$(id).options].some((o) => o.value === before)) $(id).value = before;
}

export function fillRequests(d) {
  services = d;
  $('seat').hidden = !d.lines.length;
  $('seatSvcRow').hidden = d.lines.length < 2;
  options('seatSvc', d.lines);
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
  options('hub', [...s.hubs, ...s.stores.map((x) => ({ id: 'store:' + x.id, name: `가맹점: ${x.name}` })), ...s.lockers.map((x) => ({ id: 'locker:' + x.id, name: `무인보관함: ${x.name}` }))]);
  options('toLocker', [{ id: '', name: '문 앞 (지도에서 고름)' }, ...s.lockers]);
  $('hubRow').hidden = s.type === 'pbv-delivery'; // 화물 PBV는 어디에서나 싣는다
  $('srcRow').hidden = !$('hubRow').hidden;
  $('toLockerRow').hidden = !s.lockers.length;
  $('toLocker').onchange?.();
  $('hub').onchange?.();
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

/** 요청을 보낸다. 거절된 이유는 양식 바로 아래에 보여 준다. */
async function request(path, body, errorId) {
  const err = await post(path, body);
  $(errorId).textContent = err || '';
  if (err) $('net').textContent = '';
  return !err;
}

/** box 안에 요청 양식을 넣는다 */
export function requestForms(box) {
  box.innerHTML = FORMS;
  const src = picker('pickSrc', 'srcText', '새 픽업지');
  const dest = picker('pickDest', 'destText', '새 수령지');
  const from = picker('pickFrom', 'fromText', '새 탑승지');
  const to = picker('pickTo', 'toText', '새 하차지');
  const relayFrom = picker('pickRelayFrom', 'relayFromText', '새 픽업지');
  const relayTo = picker('pickRelayTo', 'relayToText', '새 수령지');
  map.on('click', (e) => picking?.set(e.latlng));

  $('svc').onchange = fillDelivery;
  $('hub').onchange = () => { $('orderRow').hidden = !$('hub').value.startsWith('store:'); };
  $('toLocker').onchange = () => { $('destRow').hidden = !!$('toLocker').value; };
  $('delivery').onsubmit = async (e) => {
    e.preventDefault();
    const box = $('hub').value.startsWith('locker:') ? $('hub').value.slice(7) : null, toLocker = $('toLocker').value || null, destination = toLocker ? null : dest.point();
    const shop = $('hub').value.startsWith('store:') ? $('hub').value.slice(6) : null;
    const ok = shop ? await request('/orders', { serviceId: $('svc').value, store: shop, items: $('items').value, destination, toLocker, handoverMethod: $('method').value, accepts: $('accepts').checked }, 'orderError') : await request('/deliveries', {
      serviceId: $('svc').value, hub: box ? null : $('hub').value || null, pickup: $('srcRow').hidden ? null : src.point(), fromLocker: box, toLocker, destination, weightKg: Number($('weight').value), size: $('size').value,
      temperature: $('temperature').value, handoverMethod: $('method').value, deadlineMin: Number($('deadline').value), noRecipient: $('noRecipient').checked,
    }, 'orderError');
    if (ok) dest.set(null), src.set(null);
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

  $('seatForm').onsubmit = (e) => {
    e.preventDefault();
    request('/bookings/random', { serviceId: $('seatSvc').value, count: Number($('seatCount').value) }, 'seatError');
  };

  $('callSvc').onchange = fillCall;
  $('callForm').onsubmit = async (e) => {
    e.preventDefault();
    const ok = await request('/calls', {
      serviceId: $('callSvc').value, pickup: from.point(), dropoff: to.point(), passengers: Number($('passengers').value), assist: $('assist').value || null, pickupTime: ($('bookRow').hidden ? '' : $('bookAt').value) || null, noPassenger: $('noPassenger').checked, hold: $('hold').checked,
    }, 'callError');
    if (!ok) return;
    from.set(null);
    to.set(null);
    $('bookAt').value = '';
  };
  $('callRandom').onclick = () => request('/calls/random', { serviceId: $('callSvc').value }, 'callError');
}
