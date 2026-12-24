// ODD: 구역 정의(OddZoneSet) 편집 화면과, 서비스·차량이 쓰는 ODD 입력 부품.
// 항목은 지도 구역, 도로 종류, 제한 속도, 시간대, 날씨, 보도 폭·경사 6가지다.
import { useState } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Chips, issuesAt, setOrDelete } from './form.jsx';
import { edit, frameFor, mapIdOf, context, state } from './store.js';
import { MapOrigin } from './common.jsx';
import { TIME_LABEL, WEATHER_LABEL, ROAD_LABEL } from './rules.js';

export const TIME_OPTS = Object.entries(TIME_LABEL);
export const WEATHER_OPTS = Object.entries(WEATHER_LABEL);
export const ROAD_OPTS = Object.entries(ROAD_LABEL);
const ZONE_COLORS = ['#2563eb', '#b45309', '#047857', '#7c3aed', '#be123c', '#0e7490'];

// ODD를 한 줄로: 구역 이름 (날씨) 시간대
export function oddText(odd) {
  if (!odd) return 'ODD 미설정';
  const zones = context().registry.zones;
  const names = (odd.zones || []).map((z) => zones.get(z)?.name || z).join(', ');
  return `ODD ${names}${odd.weather ? ` (${odd.weather.map((w) => WEATHER_LABEL[w]).join('·')})` : ''}${odd.timeOfDay ? ` ${odd.timeOfDay.map((w) => TIME_LABEL[w]).join('·')}` : ''}`;
}

const zoneOpts = () => [...context().registry.zones.values()].map((z) => [z.id, z.name || z.id]);

// 서비스가 필요로 하는 ODD: 구역, 운행해야 하는 시간대·날씨
export function OddNeedFields({ odd, onChange, issues }) {
  const v = odd || { zones: [] };
  const set = (k, x) => {
    const next = { ...v };
    setOrDelete(next, k, x);
    onChange(next.zones && next.zones.length ? next : undefined);
  };
  const opts = zoneOpts();
  return (
    <div class="odd-box">
      <Field label="필요한 ODD 구역" wide issues={issues}>
        <Chips value={v.zones || []} options={opts} onChange={(x) => set('zones', x)} />
        {!opts.length && <span class="muted small">정의된 ODD 구역이 없습니다. 위의 ‘ODD’ 메뉴에서 먼저 만드세요.</span>}
      </Field>
      <Field label="운행해야 하는 시간대">
        <Chips value={v.timeOfDay || []} options={TIME_OPTS} onChange={(x) => set('timeOfDay', x)} />
      </Field>
      <Field label="운행해야 하는 날씨">
        <Chips value={v.weather || []} options={WEATHER_OPTS} onChange={(x) => set('weather', x)} />
      </Field>
      <span class="hint">차량을 배정할 때 차량 ODD가 이 조건을 모두 덮는지 확인합니다.</span>
    </div>
  );
}

// 차량이 운행할 수 있는 ODD: 구역, 시간대·날씨(비우면 제한 없음), 최고 속도, 배송로봇은 보도 폭·경사
export function OddCapFields({ odd, onChange, robot }) {
  const v = odd || { zones: [] };
  const set = (k, x) => {
    const next = { ...v };
    setOrDelete(next, k, x);
    onChange(next.zones && next.zones.length ? next : undefined);
  };
  return (
    <div class="odd-box wide">
      <Field label="운행할 수 있는 ODD 구역" wide>
        <Chips value={v.zones || []} options={zoneOpts()} onChange={(x) => set('zones', x)} />
      </Field>
      <Field label="운행할 수 있는 시간대" hint="비우면 제한 없음">
        <Chips value={v.timeOfDay || []} options={TIME_OPTS} onChange={(x) => set('timeOfDay', x)} />
      </Field>
      <Field label="운행할 수 있는 날씨" hint="비우면 제한 없음">
        <Chips value={v.weather || []} options={WEATHER_OPTS} onChange={(x) => set('weather', x)} />
      </Field>
      <Field label="자율주행 최고 속도(km/h)">
        <Num min={1} allowEmpty value={v.maxSpeedKph} onChange={(x) => set('maxSpeedKph', x)} />
      </Field>
      {robot && (
        <>
          <Field label="지나갈 수 있는 최소 보도 폭(m)">
            <Num min={0.1} allowEmpty value={v.minSidewalkWidthM} onChange={(x) => set('minSidewalkWidthM', x)} />
          </Field>
          <Field label="오를 수 있는 최대 경사(%)">
            <Num min={0} allowEmpty value={v.maxSlopePct} onChange={(x) => set('maxSlopePct', x)} />
          </Field>
        </>
      )}
    </div>
  );
}

// ODD 구역 정의 편집
export function OddEditor({ file }) {
  const doc = file.doc;
  const up = (fn) => edit(fn, file.path);
  const zones = doc.zones || [];
  const [sel, setSel] = useState(zones.length ? 0 : null);
  const [drawing, setDrawing] = useState(false);
  const mapId = mapIdOf(doc);
  const frame = frameFor(mapId);
  const issues = file.issues;
  const z = sel !== null ? zones[sel] : null;
  const servicesOf = (id) => state.files.filter((f) => f.doc?.kind === 'ServiceConfig' && f.doc.odd?.zones?.includes(id)).map((f) => f.doc.metadata?.title || f.doc.metadata?.id);
  const users = (id) => {
    const out = [];
    for (const f of state.files) {
      const d = f.doc;
      if (d?.kind === 'ServiceConfig' && d.odd?.zones?.includes(id)) out.push(d.metadata?.title || d.metadata?.id);
      if (d?.kind === 'Fleet') for (const a of d.agents || []) if (a.odd?.zones?.includes(id)) out.push(a.id);
    }
    return out;
  };

  const addZone = () => {
    const ids = new Set(context().registry.zones.keys());
    let n = 1;
    while (ids.has(`zone-${n}`)) n++;
    const at = zones.length;
    up((d) => (d.zones ||= []).push({ id: `zone-${n}`, name: `새 구역 ${n}`, area: [], roadTypes: ['general'], maxSpeedKph: 30, timeOfDay: ['day'], weather: ['clear'] }));
    setSel(at);
    setDrawing(true);
  };
  const points = z ? (z.area || []).map((l, i) => ({ key: String(i), loc: l, label: String(i + 1), kind: 'vertex', draggable: true })) : [];
  const polygons = zones.map((x, i) => ({ locs: x.area || [], color: i === sel ? ZONE_COLORS[i % ZONE_COLORS.length] : '#64748b', text: `${x.name} · ${servicesOf(x.id).join(', ') || '쓰는 서비스 없음'}` }));
  const setZ = (fn) => up((d) => fn(d.zones[sel]));
  const sidewalk = z && (z.roadTypes || []).some((r) => r === 'sidewalk' || r === 'crosswalk');

  return (
    <div class="editor two-col">
      <div class="col-map">
        <div class="toolbar">
          <button class={drawing ? 'on' : ''} disabled={!z} onClick={() => setDrawing(!drawing)}>
            {z ? `‘${z.name}’ 구역 그리기` : '구역을 고르세요'}
          </button>
          {z && (z.area || []).length > 0 && (
            <button class="small" onClick={() => (setZ((x) => (x.area = [])), setDrawing(true))}>
              다시 그리기
            </button>
          )}
          <span class="muted">구역 {zones.length}개</span>
        </div>
        <MapView
          frame={frame}
          fitKey={file.path}
          points={points}
          polygons={polygons}
          onMapClick={(lat, lon) => drawing && z && setZ((x) => (x.area ||= []).push(frame.location(lat, lon)))}
          onPointDrag={(k, lat, lon) => setZ((x) => (x.area[Number(k)] = frame.location(lat, lon)))}
          onPointContext={(k) => setZ((x) => x.area.splice(Number(k), 1))}
          hint={drawing && z ? '지도를 눌러 구역 꼭짓점 추가 · 끌어서 이동 · 우클릭 삭제' : ''}
        />
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        <section>
          <h3>
            ODD 구역
            <span class="h-btns">
              <button class="small" onClick={addZone}>
                + 구역
              </button>
            </span>
          </h3>
          <p class="muted small">서비스는 필요한 구역을, 차량은 운행할 수 있는 구역을 여기서 고른 id로 적습니다.</p>
          {issuesAt(issues, 'zones')
            .filter((i) => i.path.length <= 1)
            .map((i) => (
              <div class="err">{i.msg}</div>
            ))}
          <div class="zone-list">
            {zones.map((x, i) => (
              <button class={`zone-item${i === sel ? ' on' : ''}${issuesAt(issues, 'zones', i).length ? ' bad' : ''}`} onClick={() => (setSel(i), setDrawing(false))}>
                <span class="swatch" style={{ background: ZONE_COLORS[i % ZONE_COLORS.length] }} />
                <b>{x.name}</b>
                <span class="mono muted">{x.id}</span>
                <span class="muted small">
                  {(x.roadTypes || []).map((r) => ROAD_LABEL[r] || r).join(', ')} · {x.maxSpeedKph}km/h · 쓰는 곳 {users(x.id).length}
                </span>
              </button>
            ))}
          </div>
        </section>
        {z && (
          <section>
            <h3>
              {z.name}
              <span class="h-btns">
                <button class="small danger" onClick={() => (up((d) => d.zones.splice(sel, 1)), setSel(null))}>
                  구역 삭제
                </button>
              </span>
            </h3>
            {issuesAt(issues, 'zones', sel).map((i) => (
              <div class="err">{i.msg}</div>
            ))}
            <div class="grid">
              <Field label="이름">
                <Text value={z.name} onChange={(v) => setZ((x) => (x.name = v))} />
              </Field>
              <Field label="id" hint="서비스·차량이 이 id로 가리킵니다">
                <Text mono value={z.id} onChange={(v) => setZ((x) => (x.id = v))} />
              </Field>
              <Field label="지도 구역 (꼭짓점 위도·경도)" wide hint="지도에 찍으면 위도·경도가 함께 저장됩니다. 숫자를 직접 고치거나 좌표로 꼭짓점을 추가할 수도 있습니다." issues={issuesAt(issues, 'zones', sel, 'area')}>
                <VertexTable area={z.area || []} frame={frame} onChange={(fn) => setZ((x) => fn((x.area ||= [])))} />
              </Field>
              <Field label="도로 종류" wide>
                <Chips value={z.roadTypes || []} options={ROAD_OPTS} onChange={(v) => setZ((x) => (x.roadTypes = v))} />
              </Field>
              <Field label="제한 속도(km/h)">
                <Num min={1} value={z.maxSpeedKph} onChange={(v) => setZ((x) => (x.maxSpeedKph = v))} />
              </Field>
              <Field label="시간대" hint="자율주행을 허용하는 시간대">
                <Chips value={z.timeOfDay || []} options={TIME_OPTS} onChange={(v) => setZ((x) => (x.timeOfDay = v))} />
              </Field>
              <Field label="날씨" wide hint="자율주행을 허용하는 날씨">
                <Chips value={z.weather || []} options={WEATHER_OPTS} onChange={(v) => setZ((x) => (x.weather = v))} />
              </Field>
              {sidewalk && (
                <>
                  <Field label="가장 좁은 보도 폭(m)">
                    <Num min={0.1} allowEmpty value={z.sidewalk?.minWidthM} onChange={(v) => setZ((x) => setOrDelete((x.sidewalk ||= {}), 'minWidthM', v) || (!Object.keys(x.sidewalk).length && delete x.sidewalk))} />
                  </Field>
                  <Field label="가장 가파른 경사(%)">
                    <Num min={0} allowEmpty value={z.sidewalk?.maxSlopePct} onChange={(v) => setZ((x) => setOrDelete((x.sidewalk ||= {}), 'maxSlopePct', v) || (!Object.keys(x.sidewalk).length && delete x.sidewalk))} />
                  </Field>
                </>
              )}
              <Field label="쓰는 서비스·차량" wide>
                <span>{users(z.id).join(', ') || '아직 없음'}</span>
              </Field>
            </div>
          </section>
        )}
      </div>
    </div>
  );
}

// 구역 꼭짓점을 위도·경도로 보고 고친다
function VertexTable({ area, frame, onChange }) {
  const lat = (l) => frame.latLngOf(l)[0];
  const lon = (l) => frame.latLngOf(l)[1];
  const r7 = (v) => Math.round(v * 1e7) / 1e7;
  return (
    <div>
      {area.length < 3 && <span class="muted small">왼쪽 지도에서 꼭짓점을 3개 이상 찍거나 아래에서 좌표로 추가하세요.</span>}
      {area.length > 0 && (
        <table class="tbl vertex-tbl">
          <thead>
            <tr>
              <th>#</th>
              <th>위도</th>
              <th>경도</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {area.map((l, i) => (
              <tr>
                <td class="c">{i + 1}</td>
                <td>
                  <Num step="any" value={r7(lat(l))} onChange={(v) => typeof v === 'number' && onChange((a) => (a[i] = frame.location(v, lon(a[i]))))} />
                </td>
                <td>
                  <Num step="any" value={r7(lon(l))} onChange={(v) => typeof v === 'number' && onChange((a) => (a[i] = frame.location(lat(a[i]), v)))} />
                </td>
                <td>
                  <button class="icon danger" aria-label="꼭짓점 삭제" onClick={() => onChange((a) => a.splice(i, 1))}>
                    ✕
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <button
        class="small"
        onClick={() =>
          onChange((a) => {
            const last = a.at(-1);
            const [la, lo] = last ? frame.latLngOf(last) : [frame.origin.lat, frame.origin.lon];
            a.push(frame.location(la + 0.0005, lo + 0.0005));
          })
        }
      >
        + 좌표로 꼭짓점 추가
      </button>
    </div>
  );
}
