// 서비스 에디터와 잇는 것: 에디터 켜기와 열기, 저장된 설정 알림
import { WORLD, el, me, call } from './common.js';

const DAYS = { mon: '월', tue: '화', wed: '수', thu: '목', fri: '금', sat: '토', sun: '일' };
const EDITABLE = /^(YAML\/)?(routes|odd|fleet|services|assignments|relay-hubs|lockers|infra)\//;
/** 에디터에서 고칠 것들을 다시 받아 그리는 함수 */
let reload = null;
const here = ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname); // 에디터는 서버가 있는 컴퓨터에서만 열린다
let wanted = null; // 에디터가 켜지면 열 항목 { file, title }

export function days(list) {
  const key = Object.keys(DAYS).filter((d) => list?.includes(d)).join();
  return { 'mon,tue,wed,thu,fri,sat,sun': '매일', 'mon,tue,wed,thu,fri': '평일', 'sat,sun': '주말' }[key] || key.split(',').map((d) => DAYS[d]).join('·');
}

/** 이미 연 에디터 탭이 있으면 그 탭을 쓴다 */
const showEditor = (editor, file) => window.open(editor.url + '/' + (file ? '#open=' + encodeURIComponent(file) : ''), 'mission-service-editor');

async function startEditor(want) {
  wanted = want;
  await call('/config/editor', {}, 'scenarioError');
  await reload();
}

export function editButton(editor, file, title, label) {
  if (!here || me.role !== 'ADMIN' || (file && !EDITABLE.test(file))) return null;
  const on = editor.state === 'ON' || editor.state === 'OTHER_FOLDER';
  return el('button', { type: 'button', textContent: label, disabled: editor.state === 'STARTING', onclick: () => (on ? showEditor(editor, file) : startEditor({ file, title })) });
}

const FOLDER = { routes: '노선', odd: 'ODD 구역', fleet: '차량', services: '서비스', assignments: '배정표', 'relay-hubs': '중계거점', lockers: '무인보관함', infra: '이동형 인프라' };
export const folderOf = (file) => FOLDER[file.split('/').at(-2)];

export function editorLine(e) {
  if (!here) return el('p', { class: 'soft', textContent: '고치려면 서버가 있는 컴퓨터에서 관제 화면을 여세요. 서비스 에디터는 그 컴퓨터에서만 열립니다.' });
  if (me.role !== 'ADMIN') return null;
  if (e.state === 'STARTING') return el('p', { class: 'soft', textContent: '서비스 에디터를 켜는 중입니다. 처음에는 몇 분 걸릴 수 있습니다.' });
  if (e.state === 'OFF') {
    return el('div', {}, e.problem ? el('p', { class: 'ALERT', textContent: e.problem }) : null,
      el('div', { class: 'actions' }, el('span', { class: 'soft', textContent: '서비스 에디터가 꺼져 있습니다.' }), el('button', { type: 'button', textContent: '에디터 켜기', onclick: () => startEditor(null) })));
  }
  return el('div', {},
    e.state === 'OTHER_FOLDER' ? el('p', { class: 'WARN', textContent: `에디터가 다른 폴더(${e.folder})를 고치고 있어 저장해도 여기에 나오지 않습니다. 에디터의 저장 폴더를 위의 폴더로 바꾸세요.` }) : null,
    wanted?.file ? el('div', { class: 'actions' }, el('span', { textContent: '에디터가 켜졌습니다.' }), el('button', { type: 'button', class: 'primary', textContent: `${wanted.title} 열기`, onclick: () => { showEditor(e, wanted.file); wanted = null; reload(); } }))
      : el('div', { class: 'actions' }, editButton(e, null, '', '서비스 에디터 열기')));
}

/** 저장한 설정과 운행하는 설정이 다르면 알린다 */
export function applyLine(s, apply) {
  const errors = s.problems.length + s.scenarios.reduce((n, x) => n + x.problems.length, 0);
  const using = s.running ? '지금은 이전 설정으로 운행합니다.' : '그때까지는 운행하지 않습니다.';
  if (errors) return el('p', { class: 'ALERT', textContent: `저장된 설정에 오류가 ${errors}건 있습니다. 고친 뒤 운행에 반영하세요. ${using}` });
  if (!s.changed.length) return el('p', { class: 'soft', textContent: `서비스 ${s.scenarios.length}개를 모두 불러왔습니다.` });
  return el('div', {},
    el('p', { class: 'WARN', title: s.changed.join('\n'), textContent: `저장했지만 아직 운행에 반영하지 않은 파일이 ${s.changed.length}개 있습니다. 이미 시작한 임무는 전의 설정으로 끝까지 갑니다.` }),
    me.role === 'ADMIN' ? el('div', { class: 'actions' }, el('button', { type: 'button', class: 'primary', textContent: '운행에 반영', onclick: apply })) : null);
}

/** 저장된 설정을 5초마다, 그리고 에디터에서 저장하고 돌아왔을 때 다시 받는다 */
export function watchScenarios(draw) {
  reload = async () => {
    try {
      const r = await fetch(WORLD + '/scenarios');
      if (r.ok) draw(await r.json(), wanted);
    } catch {
      // 연결이 끊긴 것은 상태를 받는 쪽이 알린다
    }
  };
  reload();
  setInterval(reload, 5000);
  window.addEventListener('focus', reload);
  return reload;
}

/** 첫 화면의 에디터 카드. 꺼져 있으면 켜고, 켜져 있으면 연다 */
export function editorCard(e) {
  const can = here && me.role === 'ADMIN', on = e.state === 'ON' || e.state === 'OTHER_FOLDER';
  const now = !here ? '서버가 있는 컴퓨터에서만 열 수 있습니다' : !can ? '관리자만 열 수 있습니다' : e.state === 'STARTING' ? '켜는 중입니다. 처음에는 몇 분 걸릴 수 있습니다' : on ? '켜져 있음. 누르면 엽니다' : e.problem || '꺼져 있음. 누르면 켭니다';
  return el('button', { type: 'button', class: 'choice', disabled: !can || e.state === 'STARTING', onclick: () => (on ? showEditor(e, null) : startEditor(null)) },
    el('b', { textContent: '서비스 에디터' }), el('span', { textContent: '서비스, 노선, 차량, 배정을 만들고 고칩니다.' }), el('span', { class: e.problem ? 'ALERT' : 'soft', textContent: now }), el('span', { id: 'scenarioError', class: 'ALERT', role: 'alert' }));
}
