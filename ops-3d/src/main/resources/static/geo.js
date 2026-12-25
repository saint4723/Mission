// 위도·경도와 미터 좌표를 오간다. 세종시 크기에서는 평면으로 보아도 된다.
const LAT0 = 36.4801, LON0 = 127.289;
const PER_LAT = 111_319.49, PER_LON = PER_LAT * Math.cos((LAT0 * Math.PI) / 180);
export const toXY = ([lat, lon]) => [(lon - LON0) * PER_LON, (lat - LAT0) * PER_LAT];
export const toLngLat = ([x, y]) => [LON0 + x / PER_LON, LAT0 + y / PER_LAT];

/** 자료 파일의 점들(위도, 경도, 1e-6도, 앞 점과의 차이)을 [위도, 경도] 목록으로 푼다 */
export function points(flat) {
  const out = [];
  for (let i = 0, lat = 0, lon = 0; i < flat.length; i += 2) out.push([(lat += flat[i]) / 1e6, (lon += flat[i + 1]) / 1e6]);
  return out;
}
export const distance = (a, b) => Math.hypot(b[0] - a[0], b[1] - a[1]);
