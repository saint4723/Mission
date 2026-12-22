// 서비스 설정(ServiceConfig)의 부품: 지도(운행 구역·가상 정류장·배송 거점)와 운영 시간.
// 단계별 설정 화면(wizard.jsx)이 이 부품들을 쓴다.
import { useState } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Chips, Time, issuesAt } from './form.jsx';
import { edit, frameFor, mapIdOf, context } from './store.js';
import { MapOrigin } from './common.jsx';
import { DAYS, DAY_LABEL } from './rules.js';

export const DAY_OPTS = DAYS.map((d) => [d, DAY_LABEL[d]]);

// 지도: DRT·배송로봇 운행 구역, 가상 정류장, 배송 거점. editable이 아니면 보기만 한다
export function ServiceMap({ file, editable = true }) {
  const doc = file.doc;
  const up = (fn) => edit(fn, file.path);
  const ctx = context();
  const isDrt = doc.serviceType === 'drt';
  const [mode, setMode] = useState(doc.area?.length >= 3 ? (isDrt ? 'vstop' : null) : 'area');
  const [selV, setSelV] = useState(null);
  const hubSites = [...ctx.registry.sites.values()];
  const mapId = mapIdOf(doc, hubSites[0]?.location?.mapId || 'demo-map');
  const frame = frameFor(mapId);
  const issues = file.issues;
  const area = doc.area || [];
  const stops = doc.drt?.virtualStops || [];
  const hubs = doc.robotDelivery?.hubs || [];
  const on = editable ? mode : null;

  const onMapClick = (lat, lon) => {
    const loc = frame.location(lat, lon);
    if (on === 'area') {
      const at = selV === null ? area.length : selV + 1;
      up((d) => (d.area ||= []).splice(at, 0, loc));
      setSelV(at);
    } else if (on === 'vstop') {
      const ids = new Set(stops.map((s) => s.id));
      let n = 1;
      while (ids.has(`V${String(n).padStart(2, '0')}`)) n++;
      up((d) => (d.drt.virtualStops ||= []).push({ id: `V${String(n).padStart(2, '0')}`, name: `가상 정류장 ${n}`, location: loc }));
    }
  };
  const points = [
    ...area.map((l, i) => ({ key: `a:${i}`, loc: l, label: String(i + 1), kind: 'vertex', draggable: editable, selected: selV === i, title: '구역 꼭짓점' })),
    ...stops.map((s, i) => ({ key: `v:${i}`, loc: s.location, label: s.name || s.id, kind: 'vstop', draggable: editable, title: s.id })),
    ...(!isDrt ? hubSites.map((s) => ({ key: `h:${s.id}`, loc: s.location, label: s.name || s.id, kind: hubs.includes(s.id) ? 'hub' : 'off', title: s.kind === 'robotBase' ? '눌러서 배송 거점으로 쓰기/빼기' : '차고지 (배송 거점으로 쓸 수 없음)' })) : []),
  ];
  const onDrag = (k, lat, lon) => {
    if (!editable) return;
    const [t, i] = k.split(':');
    up((d) => {
      if (t === 'a') d.area[Number(i)] = frame.location(lat, lon);
      if (t === 'v') d.drt.virtualStops[Number(i)].location = frame.location(lat, lon);
    });
  };
  const onContext = (k) => {
    if (!editable) return;
    const [t, i] = k.split(':');
    if (t === 'a') (up((d) => d.area.splice(Number(i), 1)), setSelV(null));
    if (t === 'v') up((d) => d.drt.virtualStops.splice(Number(i), 1));
  };
  const onPoint = (k) => {
    if (!editable) return;
    const [t, i] = k.split(':');
    if (t === 'a') setSelV(Number(i) === selV ? null : Number(i));
    if (t === 'h' && ctx.registry.sites.get(i)?.kind === 'robotBase') up((d) => (d.robotDelivery.hubs = hubs.includes(i) ? hubs.filter((h) => h !== i) : [...hubs, i]));
  };
  const hint = !editable
    ? ''
    : {
        area: `지도를 눌러 운행 구역 꼭짓점 추가${selV === null ? '' : ` (${selV + 1}번 뒤)`} · 끌어서 이동 · 우클릭 삭제`,
        vstop: '지도를 눌러 가상 정류장 추가 · 끌어서 이동 · 우클릭 삭제',
      }[mode] || (!isDrt ? '로봇 거점을 눌러 배송 거점으로 쓰거나 뺍니다' : '');
  return (
    <div class="col-map">
      {editable && (
        <div class="toolbar">
          <div class="seg">
            <button class={mode === 'area' ? 'on' : ''} onClick={() => setMode(mode === 'area' ? null : 'area')}>
              운행 구역 그리기
            </button>
            {isDrt && doc.drt?.pickupMode === 'virtualStops' && (
              <button class={mode === 'vstop' ? 'on' : ''} onClick={() => setMode(mode === 'vstop' ? null : 'vstop')}>
                가상 정류장 찍기
              </button>
            )}
          </div>
          {area.length > 0 && (
            <button class="small" onClick={() => (up((d) => (d.area = [])), setMode('area'), setSelV(null))}>
              구역 지우기
            </button>
          )}
          <span class="muted">
            꼭짓점 {area.length}개{isDrt ? ` · 가상 정류장 ${stops.length}개` : ` · 배송 거점 ${hubs.length}곳`}
          </span>
        </div>
      )}
      <MapView frame={frame} fitKey={file.path} points={points} polygons={[...oddPolygons(doc.odd, ctx), { locs: area, color: isDrt ? '#6d28d9' : '#047857' }]} onMapClick={onMapClick} onPointClick={onPoint} onPointDrag={onDrag} onPointContext={onContext} hint={hint} />
      {issuesAt(issues, 'area').map((i) => (
        <div class="err pad-x">운행 구역: {i.msg}</div>
      ))}
      <MapOrigin mapId={mapId} />
    </div>
  );
}

// 서비스가 요구하는 ODD 구역을 지도에 옅게 그린다
export function oddPolygons(odd, ctx) {
  return ((odd && odd.zones) || []).map((z) => ctx.registry.zones.get(z)).filter(Boolean).map((z) => ({ locs: z.area || [], color: '#94a3b8' }));
}

// 운영 시간 (요일별 여러 줄). PBV 노선 서비스는 첫차·막차 출발 시각
export function HoursEditor({ file, pbv }) {
  const doc = file.doc;
  const up = (fn) => edit(fn, file.path);
  const issues = file.issues;
  return (
    <div>
      {(doc.hours || []).map((h, i) => (
        <div class={`hours-row${issuesAt(issues, 'hours', i).length ? ' bad' : ''}`}>
          <Chips value={h.days} options={DAY_OPTS} onChange={(v) => up((d) => (d.hours[i].days = v))} />
          <span class="inline">
            {pbv && <span class="muted small">첫차</span>}
            <Time value={h.from} onChange={(v) => up((d) => (d.hours[i].from = v))} />
            <span>~</span>
            {pbv && <span class="muted small">막차</span>}
            <Time value={h.to} onChange={(v) => up((d) => (d.hours[i].to = v))} />
          </span>
          <button class="icon danger" title="삭제" aria-label="이 시간대 삭제" onClick={() => up((d) => d.hours.splice(i, 1))}>
            ✕
          </button>
          {issuesAt(issues, 'hours', i).map((x) => (
            <div class="err">{x.msg}</div>
          ))}
        </div>
      ))}
      {issuesAt(issues, 'hours')
        .filter((i) => i.path.length === 1)
        .map((i) => (
          <div class="err">{i.msg}</div>
        ))}
      <button class="small" onClick={() => up((d) => (d.hours ||= []).push({ days: ['sat', 'sun'], from: '09:00', to: '18:00' }))}>
        + 요일·시간대 추가
      </button>
    </div>
  );
}
