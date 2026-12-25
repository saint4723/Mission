// 노선, 구역, 차량을 그리는 지도
import { FINAL, WORLD, LINK, el } from './common.js';
import { zoneLabels } from './zones.js';

export const map = L.map('map', { zoomControl: true }).setView([36.4801, 127.289], 14);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
const base = L.layerGroup().addTo(map);
const nameZones = zoneLabels(map);
const cars = new Map();
let data = null; // 받아 둔 노선, 구역, 거점
let dataVersion = null;
let asked = 0;
let drawnMap = null;
let fitted = null;
let drawn = null;
const parcels = L.layerGroup().addTo(map);
const units = L.layerGroup().addTo(map);
let drawnUnits = null;

/** 노선, 구역, 거점을 그린다. type이 있으면 그 종류의 서비스 것만 그린다. 설정이 바뀔 때만 다시 받고, 받은 것을 onData에 넘긴다 */
export async function drawMap(version, missions, onData, type = null) {
  const turn = ++asked;
  if (version !== dataVersion) {
    const r = await fetch(WORLD + '/map');
    if (!r.ok) return;
    const got = await r.json();
    if (version !== dataVersion) {
      data = got;
      dataVersion = version;
      onData?.(got);
    }
    if (turn !== asked) return; // 받는 동안 다른 것을 그리라고 했다. 그것이 그린다
  }
  const active = [...new Set(missions.map((m) => m.routeId).filter(Boolean))].sort();
  const key = JSON.stringify([version, active, type]), frame = JSON.stringify([version, type]);
  if (key === drawnMap) return;
  drawnMap = key;
  const fit = frame !== fitted;
  const only = (kind, list) => (!type || type === kind ? list : []);
  const d = { routes: only('pbv-route', data.routes), deliveries: data.deliveries.filter((s) => !type || s.type === type), calls: only('drt', data.calls), relays: only('relay-delivery', data.relays), hubs: only('relay-delivery', data.hubs), sites: data.sites };
  base.clearLayers();
  const all = [], zones = [];
  const text = (s) => el('span', { textContent: s });
  for (const r of d.routes) {
    const on = active.includes(r.id);
    L.polyline(r.line, { color: on ? '#1f5fbf' : '#8a93a1', weight: on ? 5 : 2, opacity: on ? 0.6 : 0.5, dashArray: on ? null : '4 6' }).bindTooltip(text(r.title), { sticky: true }).addTo(base);
    if (!on) continue;
    all.push(...r.line);
    for (const s of r.stops) L.circleMarker(s.at, { radius: 6, color: '#1f5fbf', weight: 2, fillColor: '#fff', fillOpacity: 1 }).bindTooltip(text(s.name)).addTo(base);
  }
  for (const s of d.deliveries) {
    zones.push({ area: s.area, text: `${s.title} · 배송 구역`, color: '#1d6b3a' });
    for (const z of s.noStop) zones.push({ area: z.area, text: `${s.title} · 정차 금지: ${z.name}`, color: '#b3261e' });
    L.polygon(s.area, { color: '#1d6b3a', weight: 1.5, dashArray: '6 5', fillOpacity: 0.04, interactive: false }).addTo(base);
    for (const z of s.noStop) L.polygon(z.area, { color: '#b3261e', weight: 1.5, fillOpacity: 0.15, bubblingMouseEvents: true }).bindTooltip(text(`${s.title} · 정차 금지: ${z.name}`), { sticky: true }).addTo(base);
    for (const l of s.lockers) L.circleMarker(l.at, { radius: 7, color: '#1d6b3a', weight: 3, fillColor: '#fff', fillOpacity: 1 }).bindTooltip(text(`무인보관함: ${l.name}`)).addTo(base);
    all.push(...s.area);
  }
  for (const s of d.calls) {
    zones.push({ area: s.area, text: `${s.title} · 호출 구역`, color: '#1f5fbf' });
    for (const z of s.noStop) zones.push({ area: z.area, text: `${s.title} · 정차 금지: ${z.name}`, color: '#b3261e' });
    L.polygon(s.area, { color: '#1f5fbf', weight: 1.5, dashArray: '6 5', fill: false, interactive: false }).addTo(base);
    for (const z of s.noStop) L.polygon(z.area, { color: '#b3261e', weight: 1.5, fillOpacity: 0.15, bubblingMouseEvents: true }).bindTooltip(text(`${s.title} · 정차 금지: ${z.name}`), { sticky: true }).addTo(base);
    all.push(...s.area);
  }
  for (const s of d.relays) {
    zones.push({ area: s.area, text: `${s.title} · 연계 배송 구역`, color: '#7a3fa0' });
    L.polygon(s.area, { color: '#7a3fa0', weight: 1.5, dashArray: '6 5', fill: false, interactive: false }).addTo(base);
    all.push(...s.area);
  }
  for (const h of d.hubs) L.circleMarker(h.at, { radius: 9, color: '#7a3fa0', weight: 3, fillColor: '#fff', fillOpacity: 1 }).bindTooltip(text(`${h.name} (${h.methods.join(', ')}, PBV ${h.capacity}대까지)`)).addTo(base);
  for (const s of d.sites) {
    L.circleMarker(s.at, { radius: 5, color: '#1b2330', weight: 2, fillColor: '#ffd666', fillOpacity: 1 }).bindTooltip(text(s.name)).addTo(base);
    if (all.length && !type) all.push(s.at);
  }
  if (fit && all.length) {
    map.fitBounds(L.latLngBounds(all).pad(0.1));
    fitted = frame;
  }
  nameZones(zones);
}

/** 요청 한 건이 지나갈 길을 화면에 맞춘다 */
export const showLine = (m) => map.fitBounds(L.latLngBounds(m.line).pad(0.25), { maxZoom: 16 });

/** 지도에서 누른 자리에 그려진, 이 서비스의 무인보관함. 없으면 null */
export function lockerAt(serviceId, at) {
  const p = map.latLngToContainerPoint([at.lat, at.lon]);
  return data?.deliveries.find((s) => s.id === serviceId)?.lockers.find((l) => map.latLngToContainerPoint(l.at).distanceTo(p) <= 12) ?? null;
}

let choosing = null; // 지도에서 자리를 고르기를 기다리는 것
/** 지도를 한 번 눌러 자리를 고른다. 다시 부르거나 Esc를 누르면 앞의 것은 null로 끝난다 */
export function choosePoint() {
  choosing?.(null);
  map.getContainer().classList.add('picking');
  return new Promise((done) => {
    const end = (at) => {
      map.off('click', click);
      removeEventListener('keydown', esc);
      map.getContainer().classList.remove('picking');
      choosing = null;
      done(at);
    };
    const click = (e) => end({ lat: e.latlng.lat, lon: e.latlng.lng }), esc = (e) => e.key === 'Escape' && end(null);
    choosing = end;
    map.on('click', click);
    addEventListener('keydown', esc);
  });
}

/** 진행 중인 배송과 호출의 출발지와 목적지 */
export function drawRequests(missions) {
  const list = missions.filter((m) => (m.delivery || m.call) && !FINAL.includes(m.state) && !(m.delivery || m.call).result);
  const key = list.map((m) => m.id + (m.call?.boardedAt ? '+' : '') + (m.delivery || m.call).pickup + (m.delivery || m.call).destination + (m.relay?.hubs.join() ?? '')).join();
  if (key === drawn) return;
  drawn = key;
  parcels.clearLayers();
  const pin = (at, s, go) => L.marker(at, { icon: L.divIcon({ html: el('span', { class: go ? 'pin go' : 'pin', textContent: s }), className: '', iconSize: [0, 0] }), interactive: false, keyboard: false }).addTo(parcels);
  for (const m of list) {
    const r = m.delivery || m.call;
    L.polyline(m.line, { color: m.call ? '#1f5fbf' : m.relay ? '#7a3fa0' : '#1d6b3a', weight: 3, opacity: 0.6, interactive: false }).addTo(parcels);
    if (m.call && !m.call.boardedAt) pin(r.pickup, `${m.title} 탑승`, true);
    pin(r.destination, m.call ? `${m.title} 하차` : m.title);
  }
}

export function drawCars(vehicles) {
  const seen = new Set();
  for (const v of vehicles) {
    if (!v.at) continue; // 한 번도 연결되지 않아 어디 있는지 모른다
    seen.add(v.id);
    let m = cars.get(v.id);
    if (!m) {
      const tag = el('span');
      m = { tag, marker: L.marker(v.at, { icon: L.divIcon({ html: tag, className: '', iconSize: [0, 0] }), keyboard: false }).addTo(map) };
      cars.set(v.id, m);
    }
    m.marker.setLatLng(v.at);
    m.marker.setZIndexOffset(v.mode === 'FAULT' ? 1000 : v.missionId ? 500 : 0);
    m.tag.className = `veh ${v.mode}` + (WORLD === '/api' ? ' ' + v.connection : '');
    m.tag.textContent = v.id;
    if (WORLD === '/api') m.tag.title = LINK[v.connection];
  }
  for (const [id, m] of cars) if (!seen.has(id)) (m.marker.remove(), cars.delete(id));
}

/** 이동형 인프라와 그 상태 */
export function drawInfra(list) {
  const key = JSON.stringify(list.map((u) => [u.id, u.name, u.at, u.linked, u.enabled, !!u.fault]));
  if (key === drawnUnits) return;
  drawnUnits = key;
  units.clearLayers();
  for (const u of list.filter((x) => x.enabled)) {
    const state = u.fault ? '장애, 교통 정보 끊김' : u.linked ? '정상' : '연결 안 됨';
    const color = u.fault ? '#b3261e' : u.linked ? '#1f6f43' : '#66707f';
    L.circleMarker(u.at, { radius: 7, color, weight: 3, dashArray: u.linked ? null : '3 3', fillColor: u.fault ? color : '#fff', fillOpacity: 1 }).bindTooltip(el('span', { textContent: `이동형 인프라 ${u.name}: ${state}` })).addTo(units);
  }
}
