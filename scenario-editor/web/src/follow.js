// 중계거점(relay-hubs)과 로봇 거점(차량 등록의 robotBase)은 따로 저장된다. 중계거점을 옮길 때 옆의 로봇 거점을 함께 옮기는 계산.
import { state, edit, context, frameFor } from './store.js';
import { metersBetween } from './geo.js';

export const NEAR_M = 150; // 이 안에 있는 로봇 거점을 중계거점의 짝으로 본다 (예시의 짝은 약 70m 떨어져 있다)

const latLngOf = (loc) => frameFor(loc.mapId).latLngOf(loc);

// loc에서 within 미터 안의 로봇 거점을 가까운 순서로
export function basesNear(loc, within = NEAR_M) {
  return [...context().registry.sites.values()]
    .filter((s) => s.kind === 'robotBase' && s.location?.mapId === loc.mapId)
    .map((site) => ({ site, m: metersBetween(latLngOf(loc), latLngOf(site.location)) }))
    .filter((x) => x.m <= within)
    .sort((a, b) => a.m - b.m)
    .map((x) => x.site);
}

// 로봇 거점들을 from에서 to까지 간 만큼 옮기고 고친 파일들을 돌려준다. 방향(theta)은 그대로 둔다
export function shiftBases(ids, from, to) {
  const [a, b] = [latLngOf(from), latLngOf(to)];
  const paths = new Set();
  for (const id of ids) {
    const f = state.files.find((x) => x.doc?.kind === 'Fleet' && (x.doc.sites || []).some((s) => s.id === id));
    if (!f) continue;
    edit((d) => {
      const site = d.sites.find((s) => s.id === id);
      const [lat, lon] = latLngOf(site.location);
      site.location = { ...site.location, ...frameFor(site.location.mapId).location(lat + b[0] - a[0], lon + b[1] - a[1]) };
    }, f.path);
    paths.add(f.path);
  }
  return [...paths];
}
