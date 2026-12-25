// 현장요원 화면. 주소의 # 뒤에 있는 열쇠로 자기 출동 한 건만 본다.
const $ = (id) => document.getElementById(id);
const api = () => '/api/field/' + encodeURIComponent(location.hash.slice(1));
let timer, confirmText;

async function send(action, button) {
  const csrf = decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
  button.disabled = true;
  try {
    const r = await fetch(`${api()}/${action}`, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrf }, body: JSON.stringify({ report: $('report').value }) });
    $('error').textContent = r.ok ? '' : (await r.json().catch(() => ({}))).error || `처리하지 못했습니다 (${r.status})`;
  } catch {
    $('error').textContent = '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.';
  }
  button.disabled = false;
  await load();
}

async function load() {
  let r;
  try {
    r = location.hash.length > 1 ? await fetch(api()) : { status: 404 };
  } catch {
    $('net').textContent = '연결이 끊겼습니다. 다시 연결하는 중입니다.';
    return;
  }
  $('net').textContent = '';
  if (r.status === 404) {
    $('title').textContent = '끝난 출동입니다';
    $('status').textContent = '더 할 일이 없습니다. 아직 끝내지 않았다면 받은 주소를 다시 확인해 주세요.';
    $('why').textContent = '';
    $('where').replaceChildren();
    $('codes').replaceChildren();
    $('taken').hidden = $('result').hidden = true;
    clearInterval(timer);
    return;
  }
  if (!r.ok) return void ($('net').textContent = '잠시 후 다시 시도합니다.');
  const f = await r.json();
  $('title').textContent = `${f.worker} 출동: ${f.agentId}`;
  $('status').textContent = f.reported ? '조치 결과를 보냈습니다' : f.todo.join(' ');
  $('why').textContent = [f.what, f.diagnosis ? `진단: ${f.diagnosis}` : ''].filter(Boolean).join(', ');
  if (f.at) {
    const a = document.createElement('a');
    a.href = `https://www.openstreetmap.org/?mlat=${f.at[0]}&mlon=${f.at[1]}#map=18/${f.at[0]}/${f.at[1]}`;
    a.target = '_blank';
    a.rel = 'noopener noreferrer';
    a.textContent = f.infra ? '설치 위치를 지도에서 보기' : '차량 위치를 지도에서 보기';
    $('where').replaceChildren(a);
  }
  $('done').textContent = f.infra ? '고침' : '조치함, 운용 가능';
  $('exclude').textContent = f.infra ? '고치지 못함' : '고치지 못함, 운용 제외';
  confirmText = f.infra ? '고치지 못했다고 알릴까요?' : '이 차량을 운용에서 뺄까요?';
  $('codes').replaceChildren();
  if (f.code) {
    const li = document.createElement('li'), title = document.createElement('b'), code = document.createElement('span');
    title.textContent = '새 로봇에 넣을 비밀번호';
    code.className = 'code';
    code.textContent = f.code;
    li.append(title, code);
    $('codes').append(li);
  }
  $('taken').hidden = !f.collecting;
  $('result').hidden = f.reported;
}

$('taken').onclick = () => send('taken', $('taken'));
$('done').onclick = () => send('done', $('done'));
$('exclude').onclick = () => confirm(confirmText) && send('exclude', $('exclude'));
timer = setInterval(load, 3000);
addEventListener('hashchange', () => location.reload());
load();
