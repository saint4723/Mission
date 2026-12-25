// 서비스 설정(ServiceConfig)의 부품: 지도(운행 구역·가상 정류장·배송 거점)와 운영 시간.
// 단계별 설정 화면(wizard.jsx)이 이 부품들을 쓴다.
import { useState } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Chips, Time, issuesAt } from './form.jsx';
import { edit, frameFor, mapIdOf, context } from './store.js';
import { MapOrigin } from './common.jsx';
import { BLOCK, DAYS, DAY_LABEL } from './rules.js';

export const DAY_OPTS = DAYS.map((d) => [d, DAY_LABEL[d]]);

// 지도: 호출형 DRT·배송로봇·PBV 화물·연계 배송의 운행 구역, PBV 정차 금지 구역, 배송 거점, 중계거점. editable이 아니면 보기만 한다
// mode·selZ를 주면 바깥(단계별 설정의 오른쪽 입력 칸)과 그리기 상태를 함께 쓴다
export function ServiceMap({ file, editable = true, draw, onOpenSite }) {
  const doc = file.doc;
  const up = (fn) => edit(fn, file.path);
  const ctx = context();
  const isDrt = doc.serviceType === 'drt';
  const isRelay = doc.serviceType === 'relay-delivery';
  const isPbvCargo = doc.serviceType === 'pbv-delivery';
  const block = BLOCK[doc.serviceType];
  const hasNoStop = isDrt || isPbvCargo; // 차도에 서는 PBV만 정차 금지 구역이 있고, 거점은 고르지 않는다
  const own = useDraw(doc);
  const { mode, setMode, selZ, setSelZ } = draw || own;
  const [selV, setSelV] = useState(null);
  const hubSites = [...(isRelay ? ctx.registry.relayHubs : ctx.registry.sites).values()];
  const hubWord = isRelay ? '중계거점' : '배송 거점';
  const mapId = mapIdOf(doc, hubSites[0]?.location?.mapId || 'demo-map');
  const frame = frameFor(mapId);
  const issues = file.issues;
  const area = doc.area || [];
  const noStop = doc[block]?.noStopZones || [];
  const stores = doc.robotDelivery?.stores || [];
  const title = doc.metadata?.title || doc.metadata?.id;
  const areaWord = isDrt ? '호출 구역' : isRelay ? '연계 배송 구역' : isPbvCargo ? 'PBV 화물 구역' : '배송 구역';
  const hubs = (isRelay ? doc.relayDelivery?.relayHubs : doc.robotDelivery?.hubs) || [];
  const on = editable ? mode : null;

  const onMapClick = (lat, lon) => {
    const loc = frame.location(lat, lon);
    if (on === 'area') {
      const at = selV === null ? area.length : selV + 1;
      up((d) => (d.area ||= []).splice(at, 0, loc));
      setSelV(at);
    } else if (on === 'nostop') {
      if (selZ === null || !noStop[selZ]) {
        const ids = new Set(noStop.map((z) => z.id));
        let n = 1;
        while (ids.has(`N${String(n).padStart(2, '0')}`)) n++;
        const at = noStop.length;
        up((d) => (d[block].noStopZones ||= []).push({ id: `N${String(n).padStart(2, '0')}`, name: `정차 금지 ${n}`, area: [loc] }));
        setSelZ(at);
      } else up((d) => d[block].noStopZones[selZ].area.push(loc));
    } else if (on === 'store') {
      const ids = new Set(stores.map((s) => s.id));
      let n = 1;
      while (ids.has(`S${String(n).padStart(2, '0')}`)) n++;
      up((d) => (d.robotDelivery.stores ||= []).push({ id: `S${String(n).padStart(2, '0')}`, name: `가맹점 ${n}`, location: loc, cookMin: 15 }));
      setMode(null);
    }
  };
  const points = [
    ...area.map((l, i) => ({ key: `a:${i}`, loc: l, label: String(i + 1), kind: 'vertex', draggable: editable, selected: selV === i, title: '구역 꼭짓점' })),
    ...(on === 'nostop' && selZ !== null && noStop[selZ] ? noStop[selZ].area.map((l, j) => ({ key: `n:${selZ}:${j}`, loc: l, label: String(j + 1), kind: 'vertex', draggable: true, title: '정차 금지 구역 꼭짓점' })) : []),
    ...stores.map((s, i) => ({ key: `s:${i}`, loc: s.location, label: s.name, kind: 'stop', draggable: editable, title: `가맹점: ${s.name}` })),
    ...(!hasNoStop ? hubSites.map((s) => ({ key: `h:${s.id}`, loc: s.location, label: isRelay ? (s.name || s.id).replace(/\s*\(.*\)$/, '') : s.name || s.id, kind: hubs.includes(s.id) ? 'hub' : 'off', title: isRelay || s.kind === 'robotBase' ? `${s.name || s.id}: 눌러서 ${hubWord}으로 쓰기/빼기` : '차고지 (배송 거점으로 쓸 수 없음)' })) : []),
  ];
  const onDrag = (k, lat, lon) => {
    if (!editable) return;
    const [t, i] = k.split(':');
    up((d) => {
      if (t === 'a') d.area[Number(i)] = frame.location(lat, lon);
      if (t === 'n') d[block].noStopZones[Number(i)].area[Number(k.split(':')[2])] = frame.location(lat, lon);
      if (t === 's') d.robotDelivery.stores[Number(i)].location = frame.location(lat, lon);
    });
  };
  const onContext = (k) => {
    const [t, i] = k.split(':');
    if (t === 'h' && !isRelay && onOpenSite) return onOpenSite(i);
    if (!editable) return;
    if (t === 'a') (up((d) => d.area.splice(Number(i), 1)), setSelV(null));
    if (t === 'n') up((d) => d[block].noStopZones[Number(i)].area.splice(Number(k.split(':')[2]), 1));
  };
  const onPoint = (k) => {
    if (!editable) return;
    const [t, i] = k.split(':');
    if (t === 'a') setSelV(Number(i) === selV ? null : Number(i));
    if (t !== 'h') return;
    const next = hubs.includes(i) ? hubs.filter((h) => h !== i) : [...hubs, i];
    if (isRelay) up((d) => (d.relayDelivery.relayHubs = next));
    else if (ctx.registry.sites.get(i)?.kind === 'robotBase') up((d) => (d.robotDelivery.hubs = next));
  };
  const hint = !editable
    ? ''
    : {
        area: `지도를 눌러 운행 구역 꼭짓점 추가${selV === null ? '' : ` (${selV + 1}번 뒤)`} · 끌어서 이동 · 우클릭 삭제`,
        store: '지도를 눌러 가맹점의 위치를 정합니다',
        nostop: selZ === null ? '지도를 눌러 새 정차 금지 구역의 첫 꼭짓점을 찍습니다' : `‘${noStop[selZ]?.name || ''}’ 꼭짓점 추가 · 끌어서 이동 · 우클릭 삭제`,
      }[mode] || (isRelay ? '중계거점을 눌러 이 서비스에 쓰거나 뺍니다' : !hasNoStop ? '로봇 거점을 누르면 배송 거점으로 쓰거나 빼고, 우클릭하면 위치·이름을 고치러 갑니다' : '');
  return (
    <div class="col-map">
      {editable && (
        <div class="toolbar">
          <div class="seg">
            <button class={mode === 'area' ? 'on' : ''} onClick={() => setMode(mode === 'area' ? null : 'area')}>
              운행 구역 그리기
            </button>
            {hasNoStop && (
              <button class={mode === 'nostop' ? 'on' : ''} onClick={() => (setMode(mode === 'nostop' ? null : 'nostop'), setSelZ(null))}>
                정차 금지 구역 그리기
              </button>
            )}
          </div>
          {mode === 'nostop' && selZ !== null && (
            <button class="small" onClick={() => setSelZ(null)}>
              새 정차 금지 구역
            </button>
          )}
          {area.length > 0 && mode !== 'nostop' && (
            <button class="small" onClick={() => (up((d) => (d.area = [])), setMode('area'), setSelV(null))}>
              구역 지우기
            </button>
          )}
          <span class="muted">
            꼭짓점 {area.length}개{hasNoStop ? ` · 정차 금지 구역 ${noStop.length}곳` : ` · ${hubWord} ${hubs.length}곳`}
          </span>
        </div>
      )}
      <MapView frame={frame} fitKey={file.path} points={points} polygons={[...oddPolygons(doc.odd, ctx), { locs: area, color: isDrt ? '#6d28d9' : '#047857', text: `${title} · ${areaWord}` }, ...noStop.map((z) => ({ locs: z.area || [], color: '#dc2626', text: `${title} · 정차 금지: ${z.name}` }))]} onMapClick={onMapClick} onPointClick={onPoint} onPointDrag={onDrag} onPointContext={onContext} hint={hint} />
      {issuesAt(issues, 'area').map((i) => (
        <div class="err pad-x">운행 구역: {i.msg}</div>
      ))}
      <MapOrigin mapId={mapId} />
    </div>
  );
}

// 지도 그리기 상태: mode(area | nostop | store | null), selZ(그리는 정차 금지 구역 번호)
export function useDraw(doc) {
  const [mode, setMode] = useState(doc.area?.length >= 3 ? null : 'area');
  const [selZ, setSelZ] = useState(null);
  return { mode, setMode, selZ, setSelZ };
}

// 서비스가 요구하는 ODD 구역을 지도에 옅게 그린다
export function oddPolygons(odd, ctx) {
  return ((odd && odd.zones) || []).map((z) => ctx.registry.zones.get(z)).filter(Boolean).map((z) => ({ locs: z.area || [], color: '#64748b', text: `ODD 구역: ${z.name}` }));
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
