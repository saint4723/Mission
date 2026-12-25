// 보호자 화면. 주소의 # 뒤에 있는 열쇠로 승객이 보여 주기로 한 운행 하나만 본다.
const $ = (id) => document.getElementById(id);
const time = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', hour: '2-digit', minute: '2-digit' });
const hm = (iso) => time.format(new Date(iso));
const pins = {};
let map, timer;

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

function draw(g) {
  $('map').hidden = g.done;
  if (g.done) return;
  if (!map) {
    map = L.map('map').fitBounds(L.latLngBounds([g.pickup, g.destination, ...(g.vehicleAt ? [g.vehicleAt] : [])]).pad(0.3));
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
  }
  pin('pickup', g.riding ? null : g.pickup, '탑승지', 'pin');
  pin('destination', g.destination, '하차지', 'pin go');
  pin('vehicle', g.vehicleAt, g.vehicle, 'veh MOVING');
}

async function load() {
  const token = location.hash.slice(1);
  let r;
  try {
    r = token ? await fetch('/api/guardian/' + encodeURIComponent(token)) : { status: 404 };
  } catch {
    $('net').textContent = '연결이 끊겼습니다. 다시 연결하는 중입니다.';
    return;
  }
  $('net').textContent = '';
  if (r.status === 404) {
    $('title').textContent = '볼 수 있는 운행이 없습니다';
    $('status').textContent = '주소가 잘렸거나, 승객이 그만 보여 주기로 했거나, 지난 운행입니다.';
    $('when').textContent = '';
    $('messages').replaceChildren();
    $('map').hidden = true;
    clearInterval(timer);
    return;
  }
  if (!r.ok) return void ($('net').textContent = `불러오지 못했습니다 (${r.status}). 다시 시도하는 중입니다.`);
  const g = await r.json();
  $('title').textContent = g.title;
  $('status').textContent = g.status;
  $('when').textContent = g.done || !g.eta ? '' : `${g.riding ? '도착' : '차량 도착'} 예상 ${hm(g.eta)}`;
  $('messages').replaceChildren(...g.messages.toReversed().map((n) => {
    const li = document.createElement('li'), at = document.createElement('time');
    at.textContent = hm(n.at);
    li.append(at, n.text);
    return li;
  }));
  draw(g);
  if (g.done) clearInterval(timer);
}
timer = setInterval(load, 3000);
addEventListener('hashchange', () => location.reload());
load();
