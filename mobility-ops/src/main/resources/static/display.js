// 정류장(?service=노선 서비스&stop=정류장)이나 차 안(?vehicle=차량)에 걸어 두는 승객 정보 표시
const $ = (id) => document.getElementById(id);
const time = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', hourCycle: 'h23', hour: '2-digit', minute: '2-digit' });
const hm = (iso) => time.format(new Date(iso));
const inside = new URLSearchParams(location.search).has('vehicle');
const AD_MS = 10_000; // 광고 하나를 보이는 시간

const cell = (text) => {
  const td = document.createElement('td');
  td.textContent = text;
  return td;
};

async function load() {
  let r;
  try {
    r = await fetch('/api/seats/display' + location.search);
  } catch {
    $('net').textContent = '연결이 끊겼습니다. 다시 연결하는 중입니다.';
    return;
  }
  $('net').textContent = '';
  if (r.status === 404) {
    $('title').textContent = '표시할 정류장이나 차량을 찾을 수 없습니다';
    $('none').hidden = false;
    $('none').textContent = '주소에 service와 stop, 또는 vehicle을 넣어 주세요.';
    return;
  }
  if (!r.ok) return void ($('net').textContent = '잠시 후 다시 시도합니다.');
  const d = await r.json();
  $('title').textContent = d.title;
  $('clock').textContent = hm(d.now);
  $('what').textContent = inside ? '정류장' : '방면';
  $('rows').replaceChildren(...d.rows.map((x) => {
    const tr = document.createElement('tr');
    tr.append(cell(x.name), cell(hm(x.planned)), cell(x.note ?? hm(x.eta)));
    return tr;
  }));
  $('none').hidden = d.rows.length > 0;
  $('none').textContent = '남은 운행편이 없습니다.';
  $('ad').hidden = !d.ads.length;
  if (d.ads.length) {
    const a = d.ads[Math.floor(Date.now() / AD_MS) % d.ads.length];
    $('adName').textContent = a.name;
    $('adText').textContent = a.text;
  }
}
load();
setInterval(load, 5000);
