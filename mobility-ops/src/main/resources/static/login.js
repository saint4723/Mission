// 로그인과 첫 관리자 만들기
const $ = (id) => document.getElementById(id);
const token = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
const send = (path, headers, body) => fetch(path, { method: 'POST', headers: { ...headers, 'X-XSRF-TOKEN': token() }, body });
let setup = false;

async function open() {
  const s = await (await fetch('/api/session')).json();
  if (s.username) return location.replace('/');
  setup = s.setup;
  for (const id of ['intro', 'codeRow', 'againRow']) $(id).hidden = !setup;
  $('code').required = $('again').required = setup;
  $('password').autocomplete = setup ? 'new-password' : 'current-password';
  if (setup) $('code').focus();
  $('go').textContent = setup ? '관리자 계정 만들기' : '로그인';
}

$('form').onsubmit = async (e) => {
  e.preventDefault();
  $('error').textContent = '';
  const username = $('username').value.trim(), password = $('password').value;
  if (setup && password !== $('again').value) return void ($('error').textContent = '두 비밀번호가 다릅니다');
  $('go').disabled = true;
  try {
    const steps = [() => send('/api/login', {}, new URLSearchParams({ username, password }))];
    if (setup) steps.unshift(() => send('/api/setup', { 'Content-Type': 'application/json' }, JSON.stringify({ code: $('code').value, username, password })));
    for (const step of steps) {
      const r = await step();
      if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || `요청 실패 (${r.status})`);
      setup = false;
    }
    location.replace('/');
  } catch (x) {
    $('error').textContent = x.message === 'Failed to fetch' ? '서버와 연결할 수 없습니다' : x.message;
    $('go').disabled = false;
  }
};
open().catch(() => ($('error').textContent = '서버와 연결할 수 없습니다'));
