// 승차점 추천. 고른 자리에서 걸어갈 수 있는 곳을 지도와 목록에 번호로 보여 주고 하나를 고르게 한다.
const NO = ['①', '②', '③'];

export const pointText = (p, i) => `${NO[i]} ${p.name ? p.name + ' ' : ''}걸어서 ${p.walkMin}분 (${p.walkM}m)`;

/** at에서 가까운 승차점을 path에 물어본다. 추천할 곳이 없으면 오류를 낸다 */
export async function recommend(path, at) {
  const r = await fetch(`${path}?lat=${at[0]}&lon=${at[1]}`);
  const got = await r.json().catch(() => null);
  if (!r.ok) throw new Error(got?.error || `승차점을 찾지 못했습니다 (${r.status})`);
  if (!got.length) throw new Error('걸어갈 수 있는 거리에 차량이 설 수 있는 곳이 없습니다. 다른 곳을 골라 주세요');
  return got;
}

/** 추천한 곳을 layer에 번호로 그린다. chosen: 고른 것의 순서, onPick: 다른 것을 누르면 부른다 */
export function drawPoints(layer, points, chosen, onPick) {
  points.forEach((p, i) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'point';
    b.textContent = NO[i];
    b.title = pointText(p, i);
    b.setAttribute('aria-pressed', String(i === chosen));
    b.onclick = (e) => (e.stopPropagation(), onPick(i));
    L.marker(p.at, { icon: L.divIcon({ html: b, className: '', iconSize: [0, 0] }), keyboard: false, zIndexOffset: 500 }).addTo(layer);
  });
}

/** 목록에서 고르는 단추들 */
export function pointButtons(points, chosen, onPick) {
  return points.map((p, i) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = pointText(p, i);
    b.setAttribute('aria-pressed', String(i === chosen));
    b.onclick = () => onPick(i);
    return b;
  });
}
