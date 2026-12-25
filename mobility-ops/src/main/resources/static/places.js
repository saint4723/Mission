// 요청은 좌표로 들어온다. 가까운 정류장, 거점의 이름을 붙여 어디인지 알아보게 한다.
const NEAR_M = 300;
let places = [];
/** 이름을 새로 받을 때마다 늘어난다. 화면을 다시 그릴지 볼 때 쓴다 */
export let placesVersion = 0;

/** @param d /api/map이 준 것 */
export function setPlaces(d) {
  places = [...d.sites, ...d.hubs, ...d.routes.flatMap((r) => r.stops), ...d.deliveries.flatMap((s) => s.lockers)];
  placesVersion++;
}

/** [위도, 경도]에서 가장 가까운 곳의 이름. 가까운 곳이 없으면 null */
export function near(at) {
  let best = null, least = NEAR_M;
  for (const p of places) {
    const m = Math.hypot((p.at[0] - at[0]) * 111000, (p.at[1] - at[1]) * 111000 * Math.cos((at[0] * Math.PI) / 180));
    if (m < least) (least = m), (best = p.name);
  }
  return best && (least < 30 ? best : `${best} 근처`);
}
