// 지도 좌표(mapId, x, y; 미터)와 위경도 사이 변환. mission-core의 GeoFrame과 같은 계산.
// 지도마다 원점(x=0, y=0)의 위경도를 정하고 x는 동쪽, y는 북쪽으로 늘어나는 국지 평면으로 본다.
const R = 6378137.0;
const rad = (d) => (d * Math.PI) / 180;
const deg = (r) => (r * 180) / Math.PI;
const round = (v, n) => {
  const f = 10 ** n;
  return Math.round(v * f) / f;
};

// 원점을 모르는 지도의 기본값: 세종시청
export const DEFAULT_ORIGIN = { lat: 36.4801, lon: 127.289 };

export function makeFrame(mapId, origin = DEFAULT_ORIGIN) {
  const { lat: oLat, lon: oLon } = origin;
  const toXY = (lat, lon) => [rad(lon - oLon) * R * Math.cos(rad(oLat)), rad(lat - oLat) * R];
  const toLatLon = (x, y) => [oLat + deg(y / R), oLon + deg(x / (R * Math.cos(rad(oLat))))];
  return {
    mapId,
    origin,
    toXY,
    toLatLon,
    // 위치 값의 [위도, 경도]. lat/lon이 적혀 있으면 그것을 쓴다
    latLngOf(loc) {
      if (!loc) return null;
      if (typeof loc.lat === 'number' && typeof loc.lon === 'number') return [loc.lat, loc.lon];
      return toLatLon(Number(loc.x) || 0, Number(loc.y) || 0);
    },
    // 위경도로 위치 값을 만든다. x, y는 0.1 m, 위경도는 소수 7자리
    location(lat, lon, withLatLon = true) {
      const [x, y] = toXY(lat, lon);
      const loc = { mapId, x: round(x, 1), y: round(y, 1) };
      if (withLatLon) Object.assign(loc, { lat: round(lat, 7), lon: round(lon, 7) });
      return loc;
    },
  };
}

// 두 [위도, 경도] 사이의 직선거리(미터)
export function metersBetween([lat1, lon1], [lat2, lon2]) {
  const h = Math.sin(rad(lat2 - lat1) / 2) ** 2 + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(rad(lon2 - lon1) / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}

// 점들을 감싸는 네모의 가운데
export function middleOf(points) {
  const mid = (k) => (Math.min(...points.map((p) => p[k])) + Math.max(...points.map((p) => p[k]))) / 2;
  return [mid(0), mid(1)];
}

// 위경도가 함께 적힌 위치 하나로 원점을 거꾸로 구한다
export function originFromSample(loc) {
  const lat = loc.lat - deg(loc.y / R);
  const lon = loc.lon - deg(loc.x / (R * Math.cos(rad(lat))));
  return { lat, lon };
}

// 문서 안의 모든 위치 값 (mapId, x, y를 가진 객체)
export function locationsIn(value, out = []) {
  if (Array.isArray(value)) value.forEach((v) => locationsIn(v, out));
  else if (value && typeof value === 'object') {
    if (typeof value.mapId === 'string' && 'x' in value && 'y' in value) out.push(value);
    else Object.values(value).forEach((v) => locationsIn(v, out));
  }
  return out;
}
