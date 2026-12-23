// 고객 화면. 주소의 # 뒤에 있는 열쇠로 자기 요청 하나만 본다. # 뒤는 서버 기록이나 다른 사이트에 남지 않는다.
const $ = (id) => document.getElementById(id);
const time = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', hour: '2-digit', minute: '2-digit' });
const hm = (iso) => time.format(new Date(iso));
let map, pins = {}, timer;

function pin(key, at, text, kind) {
  if (!at) {
    pins[key]?.remove();
    delete pins[key];
    return;
  }
  const tag = document.createElement('span');
  tag.className = kind;
  tag.textContent = text;
  pins[key] = pins[key]?.setLatLng(at) ?? L.marker(at, { icon: L.divIcon({ html: tag, className: '', iconSize: [0, 0] }), interactive: false, keyboard: false }).addTo(map);
}

function draw(t) {
  $('map').hidden = t.done;
  if (t.done) return;
  if (!map) {
    map = L.map('map').fitBounds(L.latLngBounds([t.pickup, t.destination, ...(t.vehicleAt ? [t.vehicleAt] : [])]).pad(0.3));
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
  }
  pin('pickup', t.pickup, t.call ? '탑승지' : '보내는 곳', 'pin');
  pin('destination', t.destination, t.call ? '하차지' : '받는 곳', 'pin go');
  pin('vehicle', t.vehicleAt, t.vehicle, 'veh MOVING');
}

async function load() {
  const token = location.hash.slice(1);
  let r;
  try {
    r = token ? await fetch('/api/track/' + encodeURIComponent(token)) : { status: 404 };
  } catch {
    $('net').textContent = '연결이 끊겼습니다. 다시 연결하는 중입니다.';
    return;
  }
  $('net').textContent = '';
  if (r.status === 404) {
    $('title').textContent = '요청을 찾을 수 없습니다';
    $('status').textContent = '주소가 잘렸거나 지난 요청입니다. 받은 주소를 다시 확인해 주세요.';
    $('when').textContent = '';
    $('map').hidden = $('cancel').hidden = true;
    clearInterval(timer);
    return;
  }
  if (!r.ok) return void ($('net').textContent = '잠시 후 다시 시도합니다.');
  const t = await r.json();
  $('title').textContent = t.title;
  $('status').textContent = t.status;
  $('when').textContent = t.done ? '' : [t.eta ? `도착 예상 ${hm(t.eta)}` : '', `${t.call ? '탑승 예정' : '기한'} ${hm(t.due)}`].filter(Boolean).join(', ');
  draw(t);
  $('messages').replaceChildren(...t.messages.toReversed().map((m) => {
    const li = document.createElement('li'), at = document.createElement('time');
    at.textContent = hm(m.at);
    li.append(at, m.text);
    return li;
  }));
  $('cancel').hidden = !t.cancellable;
  if (t.done) clearInterval(timer);
}

$('cancel').onclick = async () => {
  if (!confirm('이 요청을 취소할까요? 되돌릴 수 없습니다.')) return;
  const csrf = decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');
  $('cancel').disabled = true;
  try {
    const r = await fetch(`/api/track/${encodeURIComponent(location.hash.slice(1))}/cancel`, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrf }, body: '{}' });
    $('error').textContent = r.ok ? '' : (await r.json().catch(() => ({}))).error || `취소하지 못했습니다 (${r.status})`;
  } catch {
    $('error').textContent = '서버와 연결할 수 없습니다. 잠시 후 다시 해 주세요.';
  }
  $('cancel').disabled = false;
  await load();
};
timer = setInterval(load, 3000);
addEventListener('hashchange', () => location.reload());
load();
