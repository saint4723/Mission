// 첫 화면: 어느 화면으로 들어갈지 고른다.
import { $, el, paint, openPage } from './common.js';
import { editorCard, watchScenarios } from './editor.js';

const count = (list, f) => list.filter(f).length;

function card(href, title, text, now, props = {}) {
  return el('a', { class: 'choice', href, ...props }, el('b', { textContent: title }), el('span', { textContent: text }), now && el('span', { class: now.bad ? 'ALERT' : 'soft', textContent: now.text }));
}

async function draw(editor) {
  const r = await fetch('/api/snapshot?after=' + Number.MAX_SAFE_INTEGER).catch(() => null);
  if (r?.status === 401) return location.replace('/login.html');
  $('net').textContent = r?.ok ? '' : '서버와 연결이 끊겼습니다';
  if (!r?.ok) return;
  const s = await r.json();
  const trouble = count(s.vehicles, (v) => v.mode === 'FAULT'), off = count(s.vehicles, (v) => v.connection === 'DISCONNECTED');
  paint('choices', [s.services.map((x) => x.state), s.alerts.length, s.vehicles.map((v) => [v.mode, v.connection, !!v.missionId]), editor], () => [
    card('/ops.html', '서비스 관제', '실제 시각의 운행을 보며 경고에 조치하고, 서비스를 시작하고 중지합니다.',
      s.alerts.length ? { bad: true, text: `확인할 일 ${s.alerts.length}건` } : { text: `서비스 ${s.services.length}개 중 ${count(s.services, (x) => x.state === 'RUNNING')}개 운행 중` }),
    card('/vehicles.html', '차량·로봇 상태', '차량과 로봇의 위치, 배터리, 맡은 일을 봅니다.',
      trouble ? { bad: true, text: `고장 ${trouble}대` } : off ? { text: `${s.vehicles.length}대 중 ${off}대 연결 안 됨` } : { text: `${s.vehicles.length}대 중 ${count(s.vehicles, (v) => v.missionId)}대 일하는 중` }),
    card('/simulation.html', '시뮬레이션', '에디터에서 저장한 서비스를 가상 시각으로 돌려 보고, 요청과 고장을 시험합니다.', { text: '서비스 관제의 운행은 바뀌지 않습니다' }),
    editorCard(editor),
    card('/request.html', '고객 요청 화면', '고객이 차량을 부르고 배송을 맡기는 화면입니다.', null, { target: '_blank', rel: 'noopener' }),
    card('/seats.html', '노선 좌석 예약', '승객이 노선의 운행편을 골라 좌석을 예약하는 화면입니다.', null, { target: '_blank', rel: 'noopener' }),
  ]);
}

async function start() {
  await openPage();
  watchScenarios((s) => draw(s.editor));
}
start().catch(() => { $('net').textContent = '서버와 연결이 끊겼습니다. 화면을 새로 고쳐 주세요.'; });
