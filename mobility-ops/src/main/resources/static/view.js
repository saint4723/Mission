// 관제 화면이 실제 운영과 시뮬레이션 가운데 무엇을 볼지 고르는 것 (#view, #viewing). 고르면 화면을 새로 연다. 그래야 두 운행의 것이 섞이지 않는다.
import { $, WORLD, el, paint } from './common.js';

export const SIMULATION = WORLD !== '/api';
let alerts = 0; // 시뮬레이션을 보는 동안에도 실제 운영의 경고는 알린다

function draw() {
  const choice = (name, href, on) => {
    const a = el('a', { href, textContent: name });
    if (on) a.setAttribute('aria-current', 'true');
    return a;
  };
  paint('view', alerts, () => [
    choice('실제 운영' + (alerts ? ` (경고 ${alerts}건)` : ''), location.pathname, !SIMULATION),
    choice('시뮬레이션', location.pathname + '?view=simulation', SIMULATION)]);
  $('view').classList.toggle('calling', alerts > 0);
}

async function watchReal() {
  const r = await fetch('/api/snapshot?after=' + Number.MAX_SAFE_INTEGER).catch(() => null);
  if (!r?.ok) return;
  alerts = (await r.json()).alerts.length;
  draw();
}

export function startView() {
  document.body.classList.toggle('simulating', SIMULATION);
  draw();
  if (!SIMULATION) return;
  watchReal();
  setInterval(watchReal, 5000);
}

/** 시뮬레이션을 보고 있음을 알리는 줄 */
export function showViewing(s) {
  if (!SIMULATION) return;
  paint('viewing', [s.paused, s.speed], () => [
    el('b', { textContent: '시뮬레이션을 보는 중' }),
    el('span', { textContent: s.paused ? '멈춰 있습니다. 시뮬레이션 화면에서 시작하세요.' : `가상 시각 ${s.speed}배속. 여기서 하는 일은 실제 운영에 닿지 않습니다.` }),
    el('a', { href: '/simulation.html', textContent: '시뮬레이션 화면으로' })]);
}
