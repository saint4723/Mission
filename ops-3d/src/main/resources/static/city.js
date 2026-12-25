// 바탕이 되는 도시: 땅, 물, 녹지, 길, 건물, 그리고 그 위의 노선과 서비스 구역.
import { points } from './geo.js';

const lngLat = ([lat, lon]) => [lon, lat];
const closed = (line) => [...line, line[0]];
const feature = (type, coordinates, properties = {}) => ({ type: 'Feature', geometry: { type, coordinates }, properties });
const collection = (features = []) => ({ type: 'FeatureCollection', features });
const polygon = (rings, properties) => feature('Polygon', rings.map((r) => closed(points(r).map(lngLat))), properties);
const FONT = ['Malgun Gothic', 'Noto Sans KR', 'sans-serif'];
const COLOR = { 'pbv-route': '#1f5fbf', drt: '#1f5fbf', 'robot-delivery': '#1d6b3a', 'relay-delivery': '#7a3fa0', noStop: '#b3261e' };

export const START = { center: [127.2895, 36.4805], zoom: 15, pitch: 58, bearing: -25 };

/** 지도를 만들고 도시를 그린다 */
export async function openCity(maplibre, city, roads) {
  const map = new maplibre.Map({
    container: 'map', ...START, minZoom: 11.5, maxZoom: 19.5, maxPitch: 75, attributionControl: false,
    maxBounds: [[city.bbox[0] - 0.02, city.bbox[1] - 0.02], [city.bbox[2] + 0.02, city.bbox[3] + 0.02]],
    pixelRatio: Math.min(devicePixelRatio, 1.5), // 고해상도 화면에서 내장 그래픽이 버겁지 않게 한다
    canvasContextAttributes: { antialias: true },
    style: {
      version: 8, sources: {}, layers: [{ id: 'ground', type: 'background', paint: { 'background-color': '#eceee9' } }],
      light: { anchor: 'map', position: [1.3, 215, 35], color: '#ffffff', intensity: 0.22 },
      sky: { 'sky-color': '#a9c8e6', 'horizon-color': '#e6eef4', 'fog-color': '#e6eef4', 'sky-horizon-blend': 0.6, 'horizon-fog-blend': 0.6, 'fog-ground-blend': 0.8 },
    },
  });
  map.addControl(new maplibre.NavigationControl({ visualizePitch: true }), 'top-right');
  map.addControl(new maplibre.AttributionControl({ customAttribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors, Overture Maps Foundation' }), 'bottom-right');
  await map.once('load');

  const add = (id, data, ...layers) => {
    map.addSource(id, { type: 'geojson', data, tolerance: 0.2 });
    for (const l of layers) map.addLayer({ source: id, ...l });
  };
  const byZoom = (...stops) => ['interpolate', ['exponential', 1.6], ['zoom'], ...stops];

  add('green', collection(city.green.map(([kind, ...rings]) => polygon(rings, { kind }))),
    { id: 'green', type: 'fill', paint: { 'fill-color': ['match', ['get', 'kind'], 'forest', '#c4dbbb', 'park', '#d3e7c6', 'pitch', '#bfdcc4', '#e7ead2'], 'fill-antialias': false } });
  add('water', collection(city.water.map((rings) => polygon(rings))), { id: 'water', type: 'fill', paint: { 'fill-color': '#a8cbe6' } });
  add('roads', collection(roads.edges.map(([, , ahead, back, , flat]) => feature('LineString', points(flat).map(lngLat), { kph: Math.max(ahead, back) }))),
    { id: 'walks', type: 'line', minzoom: 14.5, filter: ['==', ['get', 'kph'], 0], paint: { 'line-color': '#d9d4c8', 'line-width': byZoom(14.5, 0.6, 19, 6) } },
    { id: 'road-edges', type: 'line', filter: ['>', ['get', 'kph'], 0], layout: { 'line-cap': 'round' }, paint: { 'line-color': '#c3c8cf', 'line-width': ['interpolate', ['exponential', 1.8], ['zoom'], 12, ['case', ['>=', ['get', 'kph'], 50], 1.6, 0.6], 19, ['case', ['>=', ['get', 'kph'], 50], 46, 26]] } },
    { id: 'road-tops', type: 'line', filter: ['>', ['get', 'kph'], 0], layout: { 'line-cap': 'round' }, paint: { 'line-color': '#ffffff', 'line-width': ['interpolate', ['exponential', 1.8], ['zoom'], 12, ['case', ['>=', ['get', 'kph'], 50], 0.9, 0.2], 19, ['case', ['>=', ['get', 'kph'], 50], 42, 23]] } });

  add('areas', collection(),
    { id: 'areas', type: 'fill', paint: { 'fill-color': ['get', 'color'], 'fill-opacity': ['get', 'fill'] } },
    { id: 'area-edges', type: 'line', paint: { 'line-color': ['get', 'color'], 'line-width': 2, 'line-dasharray': [3, 2] } });
  add('lines', collection(), { id: 'lines', type: 'line', layout: { 'line-cap': 'round', 'line-join': 'round' }, paint: { 'line-color': ['get', 'color'], 'line-width': byZoom(12, 2.5, 19, 14), 'line-opacity': 0.75 } });
  add('buildings', collection(city.buildings.map(([height, , , ...rings]) => polygon(rings, { height }))),
    { id: 'buildings', type: 'fill-extrusion', minzoom: 12.5, paint: {
      'fill-extrusion-height': ['get', 'height'],
      'fill-extrusion-color': ['interpolate', ['linear'], ['get', 'height'], 3, '#eee9df', 15, '#e6e3dc', 45, '#d6dbe2', 90, '#bfcad8'],
      'fill-extrusion-vertical-gradient': true } });
  // 정류장, 거점, 요청의 출발지와 목적지는 기둥으로 세운다
  add('posts', collection(), { id: 'posts', type: 'fill-extrusion', paint: { 'fill-extrusion-color': ['get', 'color'], 'fill-extrusion-height': ['get', 'height'], 'fill-extrusion-opacity': 0.85 } });

  const text = (size, color) => ({ layout: { 'text-field': ['get', 'name'], 'text-font': FONT, 'text-size': size, 'text-anchor': 'bottom', 'text-max-width': 30, 'text-offset': [0, -0.4] }, paint: { 'text-color': color, 'text-halo-color': '#ffffff', 'text-halo-width': 1.6 } });
  add('names', collection(city.buildings.filter(([, , name]) => name && !/^[\dA-Z-]+동?$/.test(name)).map(([, , name, ring]) => feature('Point', lngLat(points(ring)[0]), { name }))),
    { id: 'names', type: 'symbol', minzoom: 15.8, ...text(11.5, '#4a5361') });
  add('places', collection(Object.entries(city.places).map(([name, at]) => feature('Point', lngLat(at), { name }))),
    { id: 'places', type: 'symbol', maxzoom: 15.8, ...text(15, '#2c3a52') });
  add('labels', collection(), { id: 'labels', type: 'symbol', ...text(13, ['get', 'color']) });
  return map;
}

/** 고른 차량이 건물 뒤에 있어도 보이게 건물을 비치게 한다 */
export const seeThrough = (map, on) => map.setPaintProperty('buildings', 'fill-extrusion-opacity', on ? 0.45 : 1);

/** 반지름 r미터의 여섯모 기둥 */
function post(at, color, height, r = 5) {
  const lat = r / 111_319, lon = lat / Math.cos((at[0] * Math.PI) / 180);
  return feature('Polygon', [closed([0, 1, 2, 3, 4, 5].map((i) => [at[1] + lon * Math.cos((i * Math.PI) / 3), at[0] + lat * Math.sin((i * Math.PI) / 3)]))], { color, height });
}

/**
 * 노선, 구역, 거점과 진행 중인 요청을 그린다. type이 있으면 그 종류의 것만.
 * 그린 곳의 [경도, 위도]를 모두 돌려준다. 화면을 맞출 때 쓴다.
 */
export function drawServices(map, d, missions, type) {
  const only = (kind, list) => (!type || type === kind ? list : []);
  const areas = [], lines = [], posts = [], labels = [], all = [];
  const label = (at, name, color) => labels.push(feature('Point', lngLat(at), { name, color }));
  const area = (a, name, color, fill) => {
    areas.push(feature('Polygon', [closed(a.map(lngLat))], { color, fill }));
    label(a.reduce((p, q) => (q[0] > p[0] ? q : p)), name, color);
    all.push(...a.map(lngLat));
  };
  const line = (l, color) => l.length > 1 && lines.push(feature('LineString', l.map(lngLat), { color }));

  for (const s of d.deliveries.filter((x) => !type || (x.type ?? 'robot-delivery') === type)) {
    area(s.area, `${s.title} · 배송 구역`, COLOR['robot-delivery'], 0.07);
    for (const z of s.noStop ?? []) area(z.area, `정차 금지: ${z.name}`, COLOR.noStop, 0.15);
  }
  for (const s of only('drt', d.calls)) {
    area(s.area, `${s.title} · 호출 구역`, COLOR.drt, 0.03);
    for (const z of s.noStop) area(z.area, `정차 금지: ${z.name}`, COLOR.noStop, 0.15);
  }
  for (const s of only('relay-delivery', d.relays)) area(s.area, `${s.title} · 연계 배송 구역`, COLOR['relay-delivery'], 0.05);
  const active = new Set(missions.map((m) => m.routeId));
  for (const r of only('pbv-route', d.routes)) {
    if (!active.has(r.id)) continue;
    line(r.line, COLOR['pbv-route']);
    all.push(...r.line.map(lngLat));
    for (const s of r.stops) posts.push(post(s.at, COLOR['pbv-route'], 14, 3)), label(s.at, s.name, COLOR['pbv-route']);
  }
  for (const h of only('relay-delivery', d.hubs)) posts.push(post(h.at, COLOR['relay-delivery'], 30, 7)), label(h.at, h.name, COLOR['relay-delivery']);
  for (const s of d.sites) posts.push(post(s.at, '#e0a100', 20, 6)), label(s.at, s.name, '#6b4e00');
  for (const m of missions) {
    const r = m.delivery ?? m.call;
    if (!r || !m.line || r.result) continue;
    const color = m.call ? COLOR.drt : m.relay ? COLOR['relay-delivery'] : COLOR['robot-delivery'];
    line(m.line, color);
    if (!m.call?.boardedAt && !m.delivery?.loaded) posts.push(post(r.pickup, '#ffffff', 26, 4)), label(r.pickup, `${m.title} ${m.call ? '탑승' : '싣는 곳'}`, color);
    posts.push(post(r.destination, color, 26, 4));
    label(r.destination, `${m.title} ${m.call ? '하차' : '받는 곳'}`, color);
  }
  for (const [id, list] of Object.entries({ areas, lines, posts, labels })) map.getSource(id).setData(collection(list));
  return all;
}
