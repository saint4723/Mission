// 여러 화면이 같이 쓰는 부품
import { useState } from 'preact/hooks';
import { state, setOrigin } from './store.js';
import { DEFAULT_ORIGIN } from './geo.js';
import { Num } from './form.jsx';

// 지도 원점 설정: 파일의 x, y(미터)를 위경도로 바꾸는 기준
export function MapOrigin({ mapId }) {
  const [open, setOpen] = useState(false);
  const o = state.origins[mapId];
  const cur = o || DEFAULT_ORIGIN;
  const how = !o ? '기본값(세종시청)' : o.learned ? '파일의 위경도에서 구함' : '직접 지정';
  return (
    <div class="origin">
      <button class="link" onClick={() => setOpen(!open)}>
        지도 {mapId} · 원점 {cur.lat.toFixed(5)}, {cur.lon.toFixed(5)} ({how}) {open ? '▲' : '▼'}
      </button>
      {open && (
        <div class="origin-form">
          <span>원점(x=0, y=0) 위도</span>
          <Num value={cur.lat} onChange={(v) => setOrigin(mapId, { lat: v, lon: cur.lon })} />
          <span>경도</span>
          <Num value={cur.lon} onChange={(v) => setOrigin(mapId, { lat: cur.lat, lon: v })} />
          <span class="muted">파일에는 x, y(미터)와 위경도가 함께 저장됩니다. 원점은 이 브라우저에 기억합니다.</span>
        </div>
      )}
    </div>
  );
}

export function IssueList({ file }) {
  if (!file) return null;
  if (!file.issues.length) return <div class="issues ok">검증 통과</div>;
  return (
    <div class="issues">
      <b>검증 오류 {file.issues.length}건</b>
      <ul>
        {file.issues.map((i) => (
          <li>
            <span class="mono">{i.path.join('.') || '(문서)'}</span> {i.msg}
          </li>
        ))}
      </ul>
    </div>
  );
}
