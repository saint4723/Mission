// 1초마다 서버 상태를 받아 화면에 넘긴다.
import { $, el, send, WORLD, t, ymd, hms } from './common.js';

let seq = 0;
let run = null;
let events = [];
let draw = null;

/** 상태를 받을 때마다 f(상태, 지금까지의 기록)를 부른다 */
export function watch(f) {
  draw = f;
  refresh();
  setInterval(refresh, 1000);
}

/** 보내고 화면을 새로 받는다. 거절되면 그 이유를 돌려준다. */
export async function post(path, body) {
  try {
    const r = await send(path, body, WORLD);
    if (r.status === 401) location.replace('/login.html');
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || `요청 실패 (${r.status})`);
    $('net').textContent = '';
  } catch (e) {
    $('net').textContent = e.message;
    return e.message;
  }
  await refresh();
  return null;
}

let busy = null;
export function refresh() {
  busy = (busy || Promise.resolve()).then(load, load);
  return busy;
}

async function load() {
  let s;
  try {
    const r = await fetch(WORLD + '/snapshot?after=' + seq);
    if (r.status === 401) return location.replace('/login.html');
    if (!r.ok) throw new Error();
    s = await r.json();
    if (run !== null && s.run !== run) { // 새 시뮬레이션이 시작됨: 기록을 처음부터 다시 받는다
      seq = 0;
      events = [];
      s = await (await fetch(WORLD + '/snapshot')).json();
    }
    if ($('net').dataset.lost) $('net').textContent = $('net').dataset.lost = '';
  } catch {
    $('net').textContent = '서버와 연결이 끊겼습니다';
    $('net').dataset.lost = '1';
    return;
  }
  run = s.run;
  if (s.events.length) {
    seq = s.events.at(-1).seq;
    events = [...events, ...s.events].slice(-300);
  }
  $('date').textContent = t(s.now, ymd);
  $('time').textContent = t(s.now, hms);
  await draw(s, events);
}

// ---------- 운영자 알림 ----------
const pageTitle = document.title;
/** 이 화면을 보고 있지 않아도 알 수 있게 확인할 일을 컴퓨터의 알림으로 띄운다. 켠 것은 이 브라우저에만 기억한다. */
let told = null;
const notifying = () => 'Notification' in window && Notification.permission === 'granted' && localStorage.getItem('notify') === 'on';
function showNotify() {
  $('notify').hidden = !('Notification' in window);
  $('notify').textContent = notifying() ? '알림 끄기' : '알림 켜기';
}
async function toggleNotify() {
  const on = !notifying();
  if (on && (await Notification.requestPermission()) !== 'granted') $('net').textContent = '브라우저가 알림을 막고 있습니다. 주소창 왼쪽의 사이트 설정에서 알림을 허용해 주세요.';
  localStorage.setItem('notify', on ? 'on' : 'off');
  showNotify();
}

/** 알림 단추를 넣는다 */
export function notifyButton() {
  $('net').before(el('button', { id: 'notify', type: 'button', title: '확인할 일이 생기면 이 컴퓨터의 알림으로 알려 줍니다', onclick: toggleNotify }));
  showNotify();
}

/** 새로 생긴 확인할 일을 알린다 */
export function tellAlerts(alerts) {
  document.title = (alerts.length ? `(${alerts.length}) ` : '') + pageTitle;
  const fresh = told === null ? [] : alerts.filter((a) => a.seq > told);
  told = Math.max(told ?? 0, ...alerts.map((a) => a.seq));
  if (!fresh.length || !notifying()) return;
  const n = new Notification(fresh.length > 1 ? `확인할 일 ${fresh.length}건` : '확인할 일', { body: fresh.slice(0, 3).map((a) => a.message).join('\n'), tag: 'alerts', renotify: true });
  n.onclick = () => (window.focus(), n.close());
}
