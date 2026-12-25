// 노선 좌석 예약 화면. 운행편과 정류장을 골라 예약하고, 이 브라우저에서 한 예약을 모아 보여 준다. 로그인 없이 쓰므로 common.js를 읽지 않는다.
const $ = (id) => document.getElementById(id);
const kst = (opt) => new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', ...opt });
const hm = kst({ hour: '2-digit', minute: '2-digit' });
const full = kst({ month: 'long', day: 'numeric', weekday: 'short', hour: '2-digit', minute: '2-digit' });
const t = (iso, f = hm) => f.format(new Date(iso));
const DAY = { mon: '월', tue: '화', wed: '수', thu: '목', fri: '금', sat: '토', sun: '일' };
const dayOf = (date) => ['sun', 'mon', 'tue', 'wed', 'thu', 'fri', 'sat'][new Date(date + 'T00:00Z').getUTCDay()];
/** 날짜(YYYY-MM-DD)에서 n일 뒤 */
const later = (date, n) => new Date(Date.parse(date + 'T00:00Z') + n * 86400_000).toISOString().slice(0, 10);
const RIDE = { CONFIRMED: ['PLANNED', '예약됨'], WAITING: ['HELD', '자리 기다림'], BOARDED: ['RUNNING', '타고 있음'], DONE: ['COMPLETED', '내림'], NO_SHOW: ['HELD', '미탑승'], CANCELLED: ['CANCELLED', '취소'], ENDED: ['CANCELLED', '끝남'] };
const csrf = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');

function el(tag, props = {}, ...kids) {
  const { ariaLabel, ...rest } = props;
  const e = Object.assign(document.createElement(tag), rest);
  if (ariaLabel) e.setAttribute('aria-label', ariaLabel);
  e.append(...kids.filter((k) => k != null));
  return e;
}

async function get(service, date) {
  const q = new URLSearchParams();
  if (service) q.set('service', service);
  if (date) q.set('date', date);
  const r = await fetch('/api/seats?' + q);
  if (r.status === 401 || r.status === 403) {
    $('form').hidden = true;
    $('closed').replaceChildren('지금은 운영자로 로그인해야 예약할 수 있습니다. ', el('a', { href: '/login.html', textContent: '로그인' }));
    return null;
  }
  if (!r.ok) throw new Error(`운행편을 불러오지 못했습니다 (${r.status})`);
  return r.json();
}

async function send(path, body) {
  const r = await fetch('/api/seats' + path, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrf() }, body: JSON.stringify(body) });
  const got = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(got.error || `처리하지 못했습니다 (${r.status})`);
  return got;
}
const reason = (x) => (x instanceof TypeError ? '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.' : x.message);

// ---------- 운행편 고르기 ----------

/** 노선, 날짜, 정류장, 운행편을 차례로 고르는 칸. 왕복이면 가는 편과 오는 편에 하나씩 쓴다 */
class Picker {
  constructor(box, name) {
    this.name = name;
    this.info = null;
    this.trip = null; // 고른 운행편의 식별자
    this.title = el('h2', { textContent: name });
    this.service = el('select', { onchange: () => this.load() });
    this.date = el('input', { type: 'date', onchange: () => this.load() });
    this.from = el('select', { onchange: () => (this.fillTo(), this.draw()) });
    this.to = el('select', { onchange: () => this.draw() });
    this.trips = el('div', { className: 'trips' });
    this.trips.setAttribute('role', 'radiogroup');
    this.trips.setAttribute('aria-label', name + '의 운행편');
    box.append(this.title, el('label', {}, '노선 ', this.service), el('label', {}, '타는 날 ', this.date), el('label', {}, '타는 정류장 ', this.from), el('label', {}, '내리는 정류장 ', this.to), this.trips);
  }

  /** 고른 노선과 날짜의 운행편을 다시 받는다 */
  async load() {
    const asked = [this.service.value, this.date.value].join();
    const info = await get(this.service.value, this.date.value).catch((x) => ($('net').textContent = reason(x), null));
    if (!info || (this.info && asked !== [this.service.value, this.date.value].join())) return; // 그사이에 다른 날을 골랐다
    $('net').textContent = '';
    this.info = info;
    this.service.replaceChildren(...info.services.map((s) => el('option', { value: s.id, textContent: s.title })));
    this.service.value = info.service ?? '';
    this.date.value = info.date;
    this.date.min = info.today;
    this.date.max = info.lastDay;
    this.stops();
    this.draw();
  }

  /** 정류장은 그날 운행편에서 읽는다. 같은 노선이면 고른 정류장을 남긴다 */
  stops() {
    const visits = this.info.trips[0]?.visits ?? [], key = visits.map((v) => v.stopId).join();
    if (this.route === key) return;
    this.route = key;
    this.visits = visits;
    this.from.replaceChildren(...visits.slice(0, -1).map((v) => el('option', { value: v.no, textContent: v.name })));
    this.fillTo();
  }

  fillTo() {
    const before = this.to.value, after = (this.visits ?? []).filter((v) => v.no > Number(this.from.value));
    this.to.replaceChildren(...after.map((v) => el('option', { value: v.no, textContent: v.name })));
    this.to.value = after.some((v) => String(v.no) === before) ? before : String(after.at(-1)?.no ?? '');
  }

  draw() {
    const from = Number(this.from.value), to = Number(this.to.value), now = Date.parse(this.info.now);
    const open = this.info.trips.filter((x) => x.visits.length > to && (!x.closed || x.closed !== '운행 끝') && Date.parse(x.visits[from].depart) > now);
    if (!open.some((x) => x.key === this.trip && !x.closed)) this.trip = null;
    const key = JSON.stringify([from, to, this.trip, open.map((x) => [x.key, x.left, x.waiting, x.closed, x.visits[from].depart, x.visits[to].arrive])]);
    if (key !== this.drawn) {
      this.drawn = key;
      const focus = this.trips.contains(document.activeElement) ? document.activeElement.value : null;
      this.trips.replaceChildren(...(open.length ? open.map((x) => {
        const radio = el('input', { type: 'radio', name: this.name, value: x.key, checked: x.key === this.trip, disabled: !!x.closed, onchange: () => { this.trip = x.key; $('error').textContent = ''; summary(); } });
        const seat = x.closed ?? (x.left ? `${x.left}석 남음` : `만석${x.waiting ? `, ${x.waiting}명 대기` : ''}`);
        return el('label', { className: 'trip' }, radio, el('b', { textContent: t(x.visits[from].depart) }), el('span', { textContent: `${t(x.visits[to].arrive)} 도착` }), el('span', { className: x.closed || !x.left ? 'WARN' : 'soft', textContent: seat }));
      }) : [el('p', { className: 'soft', textContent: '이 날에 남은 운행편이 없습니다.' })]));
      if (focus) this.trips.querySelector(`[value="${CSS.escape(focus)}"]`)?.focus();
    }
    summary();
  }

  get chosen() {
    return this.info?.trips.find((x) => x.key === this.trip) ?? null;
  }

  leg() {
    return { trip: this.trip, from: Number(this.from.value), to: Number(this.to.value) };
  }
}

const out = new Picker($('go1'), '가는 편'), back = new Picker($('go2'), '오는 편');
const used = () => ($('round').checked ? [out, back] : [out]);

/** 단추 위에 고른 것을 한 줄로 되풀이한다 */
function summary() {
  const list = used(), all = list.every((p) => p.chosen);
  out.title.hidden = !$('round').checked;
  const full1 = list.some((p) => p.chosen && !p.chosen.left);
  $('chosen').textContent = all ? list.map((p) => `${t(p.chosen.visits[p.from.value].depart, full)} ${p.from.selectedOptions[0].textContent}에서 ${p.to.selectedOptions[0].textContent}까지`).join(', ')
    + (full1 ? '. 만석인 운행편이 있어 자리가 날 때까지 기다립니다.' : '') : '탈 운행편을 골라 주세요.';
  $('go').textContent = full1 && all ? '대기에 올리기' : '예약하기';
  $('go').disabled = !all;
}

$('round').onchange = async () => {
  $('go2').hidden = !$('round').checked;
  if ($('round').checked && !back.info) {
    back.date.value = out.date.value;
    await back.load();
  }
  summary();
};
$('regular').onchange = () => {
  const on = $('regular').checked, start = out.date.value;
  $('regularFields').hidden = !on;
  $('until').required = on;
  if (!on || !out.info) return;
  $('until').min = later(start, 1);
  $('until').max = out.info.lastRegular;
  $('until').value ||= later(start, 28) < out.info.lastRegular ? later(start, 28) : out.info.lastRegular;
  if (!$('days').children.length) $('days').append(...Object.entries(DAY).map(([k, name]) => el('label', { className: 'check' }, el('input', { type: 'checkbox', value: k, checked: k === dayOf(start) }), ' ' + name)));
};

$('form').onsubmit = async (e) => {
  e.preventDefault();
  $('error').textContent = '';
  $('go').disabled = true;
  try {
    const regular = $('regular').checked;
    const got = await send('', { legs: used().map((p) => p.leg()), until: regular ? $('until').value : null, days: regular ? [...$('days').querySelectorAll(':checked')].map((x) => x.value) : null });
    remember([got.token, ...mine()]);
    out.trip = back.trip = null;
    await Promise.all([drawMine(), ...used().map((p) => p.load())]);
    $('mine').scrollIntoView({ behavior: 'smooth' });
  } catch (x) {
    $('error').textContent = reason(x);
  }
  summary();
};

// ---------- 내 예약 ----------

/** 예약을 볼 열쇠는 이 브라우저에만 남긴다 */
function mine() {
  try {
    return JSON.parse(localStorage.getItem('seats')) ?? [];
  } catch {
    return [];
  }
}
const remember = (list) => localStorage.setItem('seats', JSON.stringify(list.slice(0, 20)));
const drawn = {}; // 예약마다 마지막으로 그린 내용. 같으면 다시 그리지 않아 누르던 단추가 사라지지 않는다
let moving = null; // 다른 운행편으로 옮기려고 고르는 중인 자리

async function change(token, path, body, error) {
  error.textContent = '';
  try {
    await send(`/${encodeURIComponent(token)}/${path}`, body);
    moving = null;
  } catch (x) {
    error.textContent = reason(x);
    return;
  }
  await Promise.all([drawMine(), out.load()]);
}

async function startMoving(token, r) {
  const date = new Date(Date.parse(r.boardAt) + 9 * 3600_000).toISOString().slice(0, 10);
  const info = await get(r.service, date).catch(() => null);
  const trips = (info?.trips ?? []).filter((x) => !x.closed && x.left && x.key !== r.trip).flatMap((x) => {
    const from = x.visits.find((v) => v.name === r.from && v.depart && Date.parse(v.depart) > Date.parse(info.now));
    return from && x.visits.some((v) => v.no > from.no && v.name === r.to) ? [{ key: x.key, at: from.depart, left: x.left }] : [];
  });
  moving = { token, ride: r.no, trips };
  drawMine();
}

function rideRow(token, v, r, error) {
  const [tone, word] = RIDE[r.state], here = moving?.token === token && moving.ride === r.no;
  const button = (textContent, onclick) => el('button', { type: 'button', textContent, onclick });
  const select = here && moving.trips.length ? el('select', { ariaLabel: '옮길 운행편' }, ...moving.trips.map((x) => el('option', { value: x.key, textContent: `${t(x.at)} (${x.left}석 남음)` }))) : null;
  return el('li', {},
    el('div', { className: 'row' }, el('b', { textContent: t(r.boardAt, full) }), el('span', { className: 'state s-' + tone, textContent: word + (r.why && r.state !== 'NO_SHOW' && r.state !== 'CANCELLED' ? ` (${r.why})` : '') })),
    el('div', { textContent: `${r.from}에서 ${r.to}까지, ${t(r.alightAt)} 도착` }),
    r.eta ? el('div', { className: 'soft', textContent: `${r.state === 'BOARDED' ? r.to : r.from} 도착 예상 ${t(r.eta)}${r.vehicle ? `, 차량 ${r.vehicle}` : ''}` }) : null,
    ...r.orders.map((o, i) => el('div', {}, el('a', { href: '/track.html#' + o, textContent: `내릴 때에 맞춘 주문${r.orders.length > 1 ? ` ${i + 1}` : ''} 보기` }))),
    r.change ? el('div', { className: 'WARN', textContent: `시각표 변경: ${r.change}. ${t(r.changeBy, full)}까지 골라 주세요. 고르지 않으면 취소됩니다.` }) : null,
    r.cancellable ? el('div', { className: 'actions' },
      r.change && r.canKeep ? button('바뀐 시각으로 타기', () => change(token, 'change', { ride: r.no, trip: null }, error)) : null,
      r.state !== 'CONFIRMED' ? null : here ? null : button('다른 운행편으로 옮기기', () => startMoving(token, r)),
      select, select ? button('옮기기', () => change(token, 'change', { ride: r.no, trip: select.value }, error)) : null,
      here && !select ? el('span', { className: 'soft', textContent: '같은 날 옮길 수 있는 운행편이 없습니다.' }) : null,
      here ? button('그만두기', () => { moving = null; drawMine(); }) : null,
      button(r.state === 'WAITING' ? '대기 취소' : '취소', () => confirm(`${t(r.boardAt, full)} ${r.state === 'WAITING' ? '대기를' : '예약을'} 취소할까요?`) && change(token, 'cancel', { ride: r.no }, error))) : null);
}

/** 가게의 소개와, 돌아오는 편에서 내릴 때에 맞춰 보관함에서 받는 주문 */
function linked(token, v, error) {
  const box = el('ul', { className: 'rides', ariaLabel: '가게 소개' });
  box.append(...v.ads.map((a) => {
    const place = el('div'), open = el('button', { type: 'button', textContent: '내릴 때에 맞춰 받기' });
    open.onclick = async () => {
      open.disabled = true;
      error.textContent = '';
      try {
        const r = await fetch(`/api/seats/${encodeURIComponent(token)}/offers`);
        if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || `불러오지 못했습니다 (${r.status})`);
        const p = (await r.json()).find((x) => x.service === a.service && x.store === a.store);
        if (!p || p.offer.why) place.replaceChildren(el('p', { className: 'soft', textContent: p ? p.offer.why : '지금은 맞춰 받을 운행편이 없습니다.' }));
        else {
          const items = el('textarea', { rows: 2, maxLength: 300, value: a.text, ariaLabel: '주문 내용' });
          const go = el('button', { type: 'button', textContent: '주문하기' });
          go.onclick = async () => {
            go.disabled = true;
            error.textContent = '';
            try {
              const got = await send(`/${encodeURIComponent(token)}/order`, { service: a.service, store: a.store, items: items.value });
              try {
                localStorage.setItem('requests', JSON.stringify([got.token, ...(JSON.parse(localStorage.getItem('requests')) ?? [])].slice(0, 20)));
              } catch { /* 저장하지 못해도 예약에서 다시 찾을 수 있다 */ }
              location.href = '/track.html#' + got.token;
            } catch (x) {
              error.textContent = reason(x);
              go.disabled = false;
            }
          };
          place.replaceChildren(el('p', { textContent: `${p.stop} 옆 ${p.offer.lockerName}에서 ${t(p.offer.at)}에 받으세요.` }), items, el('div', { className: 'actions' }, go), el('p', { className: 'soft', textContent: '요금은 아직 계산하지 않습니다. 칸은 주문할 때 잡습니다.' }));
        }
      } catch (x) {
        error.textContent = reason(x);
      }
      open.disabled = false;
    };
    return el('li', {}, el('div', { className: 'row' }, el('span', {}, el('b', { textContent: a.name }), ' ' + a.text), el('span', { className: 'soft', textContent: '광고' })), el('div', { className: 'actions' }, open), place);
  }));
  return box;
}

function card(token, v) {
  const error = el('div', { className: 'ALERT' });
  error.setAttribute('role', 'alert');
  const left = v.rides.filter((r) => r.cancellable), shown = v.rides.filter((r) => r.cancellable || r.state === 'BOARDED'), past = v.rides.filter((r) => !shown.includes(r));
  const rows = shown.length ? shown : past.splice(-2);
  const near = rows.slice(0, 3), rest = rows.slice(3);
  const list = (items) => el('ul', { className: 'rides' }, ...items.map((r) => rideRow(token, v, r, error)));
  return el('div', { className: 'card' }, el('div', { className: 'row' }, el('b', { textContent: v.title }), el('span', { className: 'soft', textContent: `${v.no}번` })),
    v.code ? el('div', { className: 'row' }, el('span', { textContent: '승차 번호' }), el('span', { className: 'code', textContent: v.code })) : null,
    list(near),
    v.ads.length ? linked(token, v, error) : null,
    rest.length ? el('details', {}, el('summary', { textContent: `뒤의 ${rest.length}회 보기` }), list(rest)) : null,
    left.length > 1 ? el('div', { className: 'actions' }, el('button', { type: 'button', textContent: `남은 ${left.length}회 모두 취소`, onclick: () => confirm(`남은 ${left.length}회를 모두 취소할까요?`) && change(token, 'cancel', { ride: null }, error) })) : null,
    error,
    el('details', {}, el('summary', { textContent: `알림: ${v.notices.at(-1)?.text ?? '없음'}` }), el('ol', { className: 'notices' }, ...v.notices.toReversed().map((n) => el('li', {}, el('time', { textContent: t(n.at) }), ' ' + n.text)))),
    v.over ? el('div', { className: 'actions' }, el('button', { type: 'button', textContent: '목록에서 지우기', onclick: () => { remember(mine().filter((x) => x !== token)); drawMine(); } })) : null);
}

async function drawMine() {
  const got = await Promise.all(mine().map(async (token) => {
    const r = await fetch('/api/seats/' + encodeURIComponent(token));
    return { token, gone: r.status === 404, v: r.ok ? await r.json() : null };
  }));
  const gone = new Set(got.filter((x) => x.gone).map((x) => x.token)); // 시뮬레이션을 새로 시작하면 지난 예약은 없어진다
  if (gone.size) remember(mine().filter((x) => !gone.has(x)));
  const known = new Set(mine());
  const list = got.filter((x) => x.v && known.has(x.token)).toSorted((a, b) => a.v.over - b.v.over);
  $('mine').hidden = !list.length;
  const old = new Map([...$('mineList').children].map((e) => [e.dataset.token, e]));
  const cards = list.map(({ token, v }) => {
    const { now, ...rest } = v, key = JSON.stringify([rest, moving?.token === token ? moving : null]);
    if (drawn[token] === key && old.has(token)) return old.get(token);
    drawn[token] = key;
    const c = card(token, v), opened = [...(old.get(token)?.querySelectorAll('details') ?? [])].map((d) => d.open);
    c.querySelectorAll('details').forEach((d, i) => { d.open = opened[i] ?? false; });
    c.dataset.token = token;
    return c;
  });
  if (cards.length !== $('mineList').children.length || cards.some((c, i) => c !== $('mineList').children[i])) $('mineList').replaceChildren(...cards);
}

async function load() {
  try {
    await out.load();
    if (!$('go2').hidden) await back.load();
    if (out.info) {
      $('clock').textContent = `플랫폼 시각 ${t(out.info.now, full)}`;
      $('closed').textContent = out.info.services.length ? '' : '지금 운영하는 노선 서비스가 없습니다.';
      $('form').hidden = !out.info.services.length;
    }
    await drawMine();
  } catch {
    $('net').textContent = '서버와 연결이 끊겼습니다. 다시 연결하는 중입니다.';
  }
}
summary();
load();
setInterval(load, 5000);
