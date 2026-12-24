// 지도 구역의 이름표. 구역이 화면보다 커서 모서리가 안 보여도, 보이는 부분의 왼쪽 위에 이름을 붙인다.
// 로그인하지 않는 고객 요청 화면도 쓴다. scenario-editor/web/src/zones.js와 같은 규칙이다.
// 돌려주는 함수에 [{ area: [[위도, 경도]], text, color }]를 넘긴다
const GAP = 3;
const LEFT = 48; // 확대·축소 버튼 자리

export function zoneLabels(map) {
  const layer = L.layerGroup().addTo(map);
  let zones = [];

  const place = () => {
    layer.clearLayers();
    const size = map.getSize();
    const view = L.bounds([LEFT, GAP], [size.x - GAP, size.y - GAP]);
    const taken = [];
    for (const { area, text, color } of zones) {
      if (area.length < 3) continue;
      const line = area.map((at) => map.latLngToContainerPoint(at));
      const whole = L.bounds(line).getSize();
      if (whole.x < 14 || whole.y < 14) continue; // 멀리서 보아 점처럼 작은 구역
      const seen = L.PolyUtil.clipPolygon(line, view);
      if (!seen.length) continue;
      const at = seen.reduce((a, b) => (b.y < a.y - 1 || (Math.abs(b.y - a.y) <= 1 && b.x < a.x) ? b : a));
      const tag = document.createElement('span');
      tag.className = 'zone-name';
      tag.textContent = text;
      tag.style.color = color;
      const marker = L.marker(map.containerPointToLatLng(at), { icon: L.divIcon({ html: tag, className: '', iconSize: [0, 0] }), interactive: false, keyboard: false, zIndexOffset: -10000 }).addTo(layer);
      // 화면 밖으로 나가거나 다른 이름표를 덮으면 옮긴다
      const w = tag.offsetWidth, h = tag.offsetHeight;
      const x = Math.max(LEFT, Math.min(at.x + GAP, size.x - w - GAP));
      let y = Math.min(at.y + GAP, size.y - h - GAP);
      for (let hit; (hit = taken.find((o) => x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h)); ) y = hit.y + hit.h + 2;
      taken.push({ x, y, w, h });
      marker.setLatLng(map.containerPointToLatLng([x, y]));
    }
  };
  map.on('moveend', place);
  return (list) => {
    zones = list;
    place();
  };
}
