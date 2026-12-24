// 가상 시각을 멈추고, 빠르게 하고, 처음부터 다시 시작하는 조작 (#pause, #speed, #reset)
import { $, el } from './common.js';
import { post } from './live.js';

export function wireClock(restart) {
  $('speed').append(...[1, 10, 30, 60, 120, 300, 600].map((x) => el('option', { textContent: x })));
  $('speed').onchange = (e) => {
    post('/clock', { speed: Number(e.target.value) });
    e.target.blur();
  };
  $('reset').onsubmit = (e) => {
    e.preventDefault();
    restart();
  };
}

export function showClock(s) {
  $('pause').textContent = s.paused ? '계속' : '일시 정지';
  $('pause').onclick = () => post('/clock', { paused: !s.paused });
  if (document.activeElement !== $('speed')) $('speed').value = String(s.speed);
}
