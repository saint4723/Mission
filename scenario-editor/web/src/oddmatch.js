// 지도에 그린 노선·운행 구역이 어느 ODD 구역 안에 드는지 자동으로 찾는다.
// 비교는 위경도로 한다 (위치에 lat/lon이 있으면 그것을, 없으면 지도 원점으로 바꾼 값을 쓴다). 그래서 지도(mapId)가 달라도 비교된다.
import { frameFor } from './store.js';

const ROAD = ['general', 'busOnly'];
const WALK = ['sidewalk', 'crosswalk'];
const ll = (loc) => (loc ? frameFor(loc.mapId || 'demo-map').latLngOf(loc) : null);

// 점이 다각형 안에 있는가 (ray casting, 위경도 평면)
function inside([lat, lon], poly) {
  let hit = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const [ai, bi] = poly[i];
    const [aj, bj] = poly[j];
    if (bi > lon !== bj > lon && lat < ((aj - ai) * (lon - bi)) / (bj - bi) + ai) hit = !hit;
  }
  return hit;
}

// 선분을 약 step 미터 간격 점으로 나눈다
function densify(pts, step = 20) {
  const out = [];
  for (let i = 0; i < pts.length; i++) {
    const a = pts[i];
    out.push(a);
    const b = pts[i + 1];
    if (!b) break;
    const dy = (b[0] - a[0]) * 111320;
    const dx = (b[1] - a[1]) * 111320 * Math.cos((a[0] * Math.PI) / 180);
    const n = Math.floor(Math.hypot(dx, dy) / step);
    for (let k = 1; k < n; k++) out.push([a[0] + ((b[0] - a[0]) * k) / n, a[1] + ((b[1] - a[1]) * k) / n]);
  }
  return out;
}

function polyArea(poly) {
  let s = 0;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) s += (poly[j][1] + poly[i][1]) * (poly[j][0] - poly[i][0]);
  return Math.abs(s / 2);
}

const fits = (z, kind) => {
  const r = z.roadTypes || [];
  if (!r.length) return true;
  return r.some((t) => (kind === 'walk' ? WALK : ROAD).includes(t));
};

// pts(위경도 점들)를 담는 구역을 찾는다.
// 돌려주는 값: { best: 전부 담는 구역 중 가장 작은 것, covering: 전부 담는 구역들(작은 순), partial: [{ zone, ratio }] 일부만 담는 구역들 }
function match(pts, zones, kind) {
  const cands = zones.filter((z) => (z.area || []).length >= 3 && fits(z, kind)).map((z) => ({ zone: z, poly: z.area.map(ll) }));
  const scored = cands.map((c) => ({ ...c, ratio: pts.filter((p) => inside(p, c.poly)).length / pts.length, size: polyArea(c.poly) }));
  const covering = scored.filter((c) => c.ratio === 1).sort((a, b) => a.size - b.size);
  const partial = scored.filter((c) => c.ratio > 0 && c.ratio < 1).sort((a, b) => b.ratio - a.ratio);
  return { best: covering[0]?.zone || null, covering: covering.map((c) => c.zone), partial: partial.map((c) => ({ zone: c.zone, ratio: c.ratio })) };
}

// 노선이 지나는 길(정류장과 경유 지점, 복편 포함)
export function routePath(route) {
  const seq = (stops) => (stops || []).flatMap((s) => [s.location, ...(s.via || [])]);
  return [...seq(route?.stops), ...seq(route?.returnStops)].filter(Boolean).map(ll);
}

export function zonesForRoute(route, zones) {
  const pts = routePath(route);
  if (pts.length < 1) return null;
  return match(densify(pts), zones, 'road');
}

// 한 지점이 드는 구역 가운데 가장 작은 것. 없으면 null
export function zoneAt(loc, zones, kind) {
  return match([ll(loc)], zones, kind).best;
}

// 운행 구역(다각형)이 드는 구역. 꼭짓점과 변을 모두 본다
export function zonesForArea(area, zones, kind) {
  if (!area || area.length < 3) return null;
  const pts = area.map(ll);
  return match(densify([...pts, pts[0]]), zones, kind);
}
