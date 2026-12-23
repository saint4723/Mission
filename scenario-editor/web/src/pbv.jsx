// PBV 노선(Route)을 지도에서 그린다. 임무 명세(MissionSpec) 폼도 여기 있다 (파일 화면에서 씀)
import { useState, useEffect } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Select, issuesAt, setOrDelete } from './form.jsx';
import { edit, frameFor, mapIdOf, context, state, setActive } from './store.js';
import { MapOrigin } from './common.jsx';
import { zonesForRoute } from './oddmatch.js';

const SHAPES = [
  ['round-trip', '왕복 (종점에서 되돌아옴, 1회차 = 왕복 1회)'],
  ['one-way', '편도 (종점에서 끝나고 기점으로 회송)'],
  ['loop', '순환 (마지막 정류장 다음 첫 정류장)'],
];

const dist = (a, b) => Math.hypot(a.x - b.x, a.y - b.y);
export function pathOf(stops) {
  const out = [];
  for (const s of stops || []) {
    out.push(s.location);
    for (const v of s.via || []) out.push(v);
  }
  return out;
}
const lengthOf = (locs) => locs.reduce((sum, l, i) => (i ? sum + dist(locs[i - 1], l) : 0), 0);

function nextStopId(doc) {
  const ids = new Set([...(doc.stops || []), ...(doc.returnStops || [])].map((s) => s.id));
  let n = 1;
  while (ids.has(`S${String(n).padStart(2, '0')}`)) n++;
  return `S${String(n).padStart(2, '0')}`;
}

export function RouteEditor({ file, onOpenService, onNewService }) {
  const doc = file.doc;
  const [sel, setSel] = useState(null); // 선택한 정류장 번호
  const [mode, setMode] = useState('stop'); // stop | via
  const [target, setTarget] = useState('stops'); // stops | returnStops
  const mapId = mapIdOf(doc);
  const frame = frameFor(mapId);
  const list = doc[target] || [];
  const up = (fn) => edit(fn, file.path);

  const onMapClick = (lat, lon) => {
    const loc = frame.location(lat, lon);
    if (mode === 'via') {
      if (sel === null || !list[sel]) return;
      up((d) => (d[target][sel].via ||= []).push(loc));
      return;
    }
    const at = sel === null ? list.length : sel + 1;
    up((d) => {
      const arr = (d[target] ||= []);
      arr.splice(at, 0, { id: nextStopId(d), name: `정류장 ${arr.length + 1}`, location: loc });
    });
    setSel(at);
  };
  const keyOf = (k) => k.split(':');
  const onDrag = (key, lat, lon) => {
    const [t, i, j] = keyOf(key);
    up((d) => {
      const s = d[t][Number(i)];
      const loc = frame.location(lat, lon, true);
      if (j === undefined) s.location = { ...loc, ...(s.location.theta !== undefined ? { theta: s.location.theta } : {}) };
      else s.via[Number(j)] = loc;
    });
  };
  const onContext = (key) => {
    const [t, i, j] = keyOf(key);
    up((d) => {
      if (j === undefined) d[t].splice(Number(i), 1);
      else {
        d[t][Number(i)].via.splice(Number(j), 1);
        if (!d[t][Number(i)].via.length) delete d[t][Number(i)].via;
      }
    });
    if (j === undefined) setSel(null);
  };

  const points = [];
  for (const t of ['stops', 'returnStops']) {
    (doc[t] || []).forEach((s, i) => {
      const active = t === target;
      points.push({ key: `${t}:${i}`, loc: s.location, label: String(i + 1), kind: t === 'stops' ? 'stop' : 'ret', selected: active && sel === i, draggable: active, title: `${s.id} ${s.name}` });
      (s.via || []).forEach((v, j) => points.push({ key: `${t}:${i}:${j}`, loc: v, label: '', kind: 'via', draggable: active, title: `${s.id} → 다음 정류장 경유 지점` }));
    });
  }
  const fwd = pathOf(doc.stops);
  if (doc.shape === 'loop' && fwd.length > 2) fwd.push(fwd[0]);
  const lines = [{ locs: fwd, color: '#2563eb' }];
  if (doc.returnStops) lines.push({ locs: pathOf(doc.returnStops), color: '#d97706', dash: '6 6' });

  const issues = file.issues;
  const services = state.files.filter((f) => f.doc?.kind === 'ServiceConfig' && f.doc.serviceType === 'pbv-route' && f.doc.pbvRoute?.route === doc.metadata?.id);
  const len = lengthOf(fwd);

  return (
    <div class="editor two-col">
      <div class="col-map">
        <div class="toolbar">
          <div class="seg">
            <button class={mode === 'stop' ? 'on' : ''} onClick={() => setMode('stop')} title="지도를 누르면 선택한 정류장 뒤에 정류장을 넣습니다">정류장 찍기</button>
            <button class={mode === 'via' ? 'on' : ''} onClick={() => setMode('via')} disabled={sel === null} title="선택한 정류장에서 다음 정류장 사이에 반드시 지나는 지점">경유 지점 찍기</button>
          </div>
          {doc.shape === 'round-trip' && (
            <div class="seg">
              <button class={target === 'stops' ? 'on' : ''} onClick={() => (setTarget('stops'), setSel(null))}>왕편</button>
              <button
                class={target === 'returnStops' ? 'on' : ''}
                onClick={() => {
                  if (!doc.returnStops) up((d) => (d.returnStops = []));
                  setTarget('returnStops');
                  setSel(null);
                }}
                title="길 건너편 정류장처럼 복편이 다를 때만"
              >
                복편 따로
              </button>
            </div>
          )}
          <span class="muted">정류장 {doc.stops?.length || 0}개 · 왕편 약 {(len / 1000).toFixed(2)} km</span>
        </div>
        <MapView
          frame={frame}
          fitKey={file.path}
          points={points}
          lines={lines}
          onMapClick={onMapClick}
          onPointClick={(k) => {
            const [t, i, j] = keyOf(k);
            if (t === target && j === undefined) setSel(Number(i) === sel ? null : Number(i));
          }}
          onPointDrag={onDrag}
          onPointContext={onContext}
          hint={mode === 'via' ? '지도를 눌러 경유 지점 추가 · 점을 끌어 이동 · 우클릭으로 삭제' : `지도를 눌러 ${sel === null ? '끝에' : `${sel + 1}번 뒤에`} 정류장 추가 · 끌어서 이동 · 우클릭으로 삭제`}
        />
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        <section>
          <h3>노선 정보</h3>
          <div class="grid">
            <Field label="노선 id" issues={issuesAt(issues, 'metadata', 'id')}>
              <Text mono value={doc.metadata?.id} onChange={(v) => up((d) => (d.metadata.id = v))} />
            </Field>
            <Field label="버전">
              <Text mono value={doc.metadata?.version} onChange={(v) => up((d) => (d.metadata.version = v))} />
            </Field>
            <Field label="이름" wide>
              <Text value={doc.metadata?.title} onChange={(v) => up((d) => (d.metadata.title = v))} />
            </Field>
            <Field label="설명" wide>
              <Text value={doc.metadata?.description} onChange={(v) => up((d) => setOrDelete(d.metadata, 'description', v))} />
            </Field>
            <Field label="운행 형태" wide>
              <Select value={doc.shape || 'one-way'} options={SHAPES} onChange={(v) => up((d) => (d.shape = v))} />
            </Field>
            <Field label="ODD 구역" wide hint="노선을 그리면 노선 전체를 담는 ODD 구역을 자동으로 찾아 넣습니다" issues={issuesAt(file.issues, 'odd')}>
              <Select value={doc.odd} placeholder="노선을 그리면 자동으로 찾습니다" options={[...context().registry.zones.values()].map((z) => [z.id, z.name || z.id])} onChange={(v) => up((d) => (d.odd = v))} />
              <RouteOddHint doc={doc} up={up} />
            </Field>
            <Field label="기본 정차(초)">
              <Num integer min={0} value={doc.defaultDwellSec} onChange={(v) => up((d) => (d.defaultDwellSec = v))} />
            </Field>
          </div>
        </section>
        <section>
          <h3>
            {target === 'stops' ? '정류장 (운행 순서)' : '복편 정류장 (종점 → 기점)'}
            {target === 'returnStops' && (
              <button class="small" onClick={() => (up((d) => delete d.returnStops), setTarget('stops'))}>
                복편 지정 없애기
              </button>
            )}
          </h3>
          {issuesAt(issues, target).map((i) => (
            <div class="err">{i.msg}</div>
          ))}
          <table class="tbl">
            <thead>
              <tr>
                <th>#</th>
                <th>id</th>
                <th>이름</th>
                <th>정차(초)</th>
                <th>경유</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {list.map((s, i) => (
                <tr class={sel === i ? 'sel' : ''} onClick={() => setSel(i)}>
                  <td>{i + 1}</td>
                  <td>
                    <Text mono value={s.id} onChange={(v) => up((d) => (d[target][i].id = v))} />
                  </td>
                  <td>
                    <Text value={s.name} onChange={(v) => up((d) => (d[target][i].name = v))} />
                  </td>
                  <td>
                    <Num integer min={0} allowEmpty placeholder={String(doc.defaultDwellSec ?? 30)} value={s.dwellSec} onChange={(v) => up((d) => setOrDelete(d[target][i], 'dwellSec', v))} />
                  </td>
                  <td class="c">{s.via?.length || ''}</td>
                  <td class="row-btns">
                    <button class="icon" disabled={i === 0} title="위로" onClick={(e) => (e.stopPropagation(), up((d) => d[target].splice(i - 1, 0, ...d[target].splice(i, 1))), setSel(i - 1))}>
                      ↑
                    </button>
                    <button class="icon" disabled={i === list.length - 1} title="아래로" onClick={(e) => (e.stopPropagation(), up((d) => d[target].splice(i + 1, 0, ...d[target].splice(i, 1))), setSel(i + 1))}>
                      ↓
                    </button>
                    <button class="icon danger" title="삭제" onClick={(e) => (e.stopPropagation(), up((d) => d[target].splice(i, 1)), setSel(null))}>
                      ✕
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {!list.length && <p class="muted">지도를 눌러 첫 정류장을 찍으세요.</p>}
        </section>
        <section>
          <h3>이 노선을 쓰는 서비스</h3>
          {services.map((p) => (
            <div class="link-row">
              <a href="#" onClick={(e) => (e.preventDefault(), (onOpenService || setActive)(p.path))}>
                {p.doc.metadata.title || p.doc.metadata.id}
              </a>
              <span class="muted">
                {p.doc.pbvRoute.headwayMin}분 간격 · {(p.doc.hours || []).map((h) => `${h.from}~${h.to}`).join(', ')}
              </span>
            </div>
          ))}
          {!services.length && <p class="muted small">아직 없습니다. 노선은 여러 서비스에서 다시 쓸 수 있습니다.</p>}
          {onNewService && (
            <button onClick={() => onNewService(doc.metadata.id)} disabled={!doc.metadata?.id}>
              + 이 노선으로 PBV 노선 서비스 만들기
            </button>
          )}
        </section>
      </div>
    </div>
  );
}

// ── 임무 명세(주문): 템플릿 입력 정의대로 폼을 만든다. PBV 운행 계획이 주 대상이다.
function toLocalInput(iso) {
  const m = typeof iso === 'string' && iso.match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})/);
  return m ? `${m[1]}T${m[2]}` : '';
}
function addMinutes(iso, min) {
  const m = typeof iso === 'string' && iso.match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})/);
  if (!m) return null;
  const d = new Date(Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5]) + min * 60000);
  return `${String(d.getUTCHours()).padStart(2, '0')}:${String(d.getUTCMinutes()).padStart(2, '0')}${d.getUTCDate() !== +m[3] ? ' (다음 날)' : ''}`;
}

export function SpecEditor({ file }) {
  const doc = file.doc;
  const ctx = context();
  const up = (fn) => edit(fn, file.path);
  const [pick, setPick] = useState(null); // 지도에서 지정할 위치 파라미터 이름
  const tplName = doc.template?.name;
  const tpl = doc.template ? ctx.templates.get(`${doc.template.name}@${doc.template.version}`) : null;
  const versions = [...ctx.templates.values()].filter((t) => t.metadata.name === tplName).map((t) => String(t.metadata.version));
  const inputs = tpl?.inputs || {};
  const params = doc.params || {};
  const route = typeof params.route === 'string' ? ctx.routes.get(params.route) : null;
  const locParams = Object.entries(inputs).filter(([, s]) => s.type === 'location');
  const mapId = mapIdOf(doc, route ? mapIdOf(route) : 'demo-map');
  const frame = frameFor(mapId);
  const issues = file.issues;

  const points = [];
  const lines = [];
  if (route) {
    (route.stops || []).forEach((s, i) => points.push({ key: `r${i}`, loc: s.location, label: String(i + 1), kind: 'stop', title: s.name }));
    lines.push({ locs: pathOf(route.stops), color: '#2563eb' });
  }
  for (const [name] of locParams) if (params[name]) points.push({ key: `p:${name}`, loc: params[name], label: shortLabel(name), kind: 'depot', draggable: true, selected: pick === name });

  const setParam = (name, v) => up((d) => setOrDelete((d.params ||= {}), name, v));
  const last = tplName === 'pbv-fixed-route' && Number.isInteger(params.tripCount) && typeof params.headwayMin === 'number' ? addMinutes(params.firstDepartureTime, (params.tripCount - 1) * params.headwayMin) : null;

  return (
    <div class="editor two-col">
      <div class="col-map">
        <div class="toolbar">
          {locParams.map(([name, s]) => (
            <button class={pick === name ? 'on' : ''} onClick={() => setPick(pick === name ? null : name)}>
              {shortLabel(name)} 지도에서 지정
            </button>
          ))}
          {route && <span class="muted">노선 {route.metadata.title}</span>}
        </div>
        <MapView
          frame={frame}
          fitKey={file.path + (route ? route.metadata.id : '')}
          points={points}
          lines={lines}
          onMapClick={(lat, lon) => pick && (setParam(pick, frame.location(lat, lon)), setPick(null))}
          onPointDrag={(k, lat, lon) => k.startsWith('p:') && setParam(k.slice(2), frame.location(lat, lon))}
          hint={pick ? `지도를 눌러 ${shortLabel(pick)} 위치 지정` : '위치 파라미터는 위 버튼을 누른 뒤 지도에서 지정하거나 점을 끌어 옮깁니다'}
        />
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        <section>
          <h3>{tplName === 'pbv-fixed-route' ? 'PBV 운행 계획' : '임무 명세'}</h3>
          <div class="grid">
            <Field label="임무 id" issues={issuesAt(issues, 'metadata', 'id')}>
              <Text mono value={doc.metadata?.id} onChange={(v) => up((d) => (d.metadata.id = v))} />
            </Field>
            <Field label="우선순위 (1 높음 ~ 9)">
              <Num integer min={1} max={9} value={doc.priority} allowEmpty onChange={(v) => up((d) => setOrDelete(d, 'priority', v))} />
            </Field>
            <Field label="템플릿" issues={issuesAt(issues, 'template')}>
              <input disabled value={tplName || '(엔진이 고름)'} />
            </Field>
            <Field label="템플릿 버전">
              <Select value={String(doc.template?.version ?? '')} options={versions} onChange={(v) => up((d) => (d.template.version = v))} />
            </Field>
          </div>
        </section>
        <section>
          <h3>파라미터</h3>
          {!tpl && <p class="err">템플릿을 찾을 수 없어 파라미터 폼을 만들 수 없습니다. YAML 탭에서 고치세요.</p>}
          <div class="grid">
            {Object.entries(inputs).map(([name, s]) => (
              <Field label={labelOf(name)} hint={s.description} wide={s.type === 'location' || s.type === 'parcel'} issues={issuesAt(issues, 'params', name)}>
                <ParamInput name={name} spec={s} value={params[name]} onChange={(v) => setParam(name, v)} ctx={ctx} onPick={() => setPick(name)} />
              </Field>
            ))}
          </div>
          {last && (
            <p class="muted">
              마지막 회차 출발 {last} · 차량 1대당 약 {Math.ceil(params.tripCount / Math.max(1, params.vehicleCount || 1))}회
            </p>
          )}
        </section>
      </div>
    </div>
  );
}

const PARAM_LABEL = {
  route: '노선',
  tripCount: '운행 횟수(회차)',
  vehicleCount: '투입 차량 수',
  firstDepartureTime: '첫 회차 출발 시각',
  headwayMin: '배차 간격(분)',
  depot: '차고지',
  minPassengerCapacity: '최소 승객 정원',
  minBatteryPct: '최소 배터리(%)',
  pickup: '픽업지',
  destination: '목적지',
  base: '복귀 거점',
  parcel: '화물',
  deadline: '전달 기한',
  handoverMethod: '수령인 인증',
  handoverWaitMin: '수령 대기(분)',
  oddZone: 'ODD 구역',
};
const labelOf = (name) => (PARAM_LABEL[name] ? `${PARAM_LABEL[name]} · ${name}` : name);
const shortLabel = (name) => PARAM_LABEL[name] || name;

function ParamInput({ spec, value, onChange, ctx, onPick }) {
  if (spec.enum) return <Select value={value} options={spec.enum} onChange={onChange} />;
  switch (spec.type) {
    case 'routeRef':
      return <Select value={value} options={[...ctx.routes.values()].map((r) => [r.metadata.id, `${r.metadata.id} · ${r.metadata.title}`])} onChange={onChange} placeholder="노선 선택" />;
    case 'integer':
      return <Num integer min={spec.minimum} max={spec.maximum} value={value} onChange={onChange} allowEmpty />;
    case 'number':
      return <Num min={spec.minimum} max={spec.maximum} value={value} onChange={onChange} allowEmpty />;
    case 'boolean':
      return <input type="checkbox" checked={!!value} onChange={(e) => onChange(e.currentTarget.checked)} />;
    case 'datetime':
      return <input type="datetime-local" value={toLocalInput(value)} onChange={(e) => e.currentTarget.value && onChange(`${e.currentTarget.value}:00+09:00`)} />;
    case 'location':
      return (
        <div class="loc">
          <span class="mono">{value ? `${value.mapId} (${value.x}, ${value.y})` : '지정 안 됨'}</span>
          <button class="small" type="button" onClick={onPick}>
            지도에서 지정
          </button>
        </div>
      );
    case 'parcel':
      return <JsonInput value={value} onChange={onChange} />;
    default:
      return <Text value={value} onChange={onChange} />;
  }
}

function JsonInput({ value, onChange }) {
  const [bad, setBad] = useState(false);
  return (
    <textarea
      class={`mono${bad ? ' bad' : ''}`}
      rows={3}
      value={value === undefined ? '' : JSON.stringify(value)}
      onBlur={(e) => {
        try {
          onChange(e.currentTarget.value.trim() ? JSON.parse(e.currentTarget.value) : undefined);
          setBad(false);
        } catch {
          setBad(true);
        }
      }}
    />
  );
}

// 노선이 지나는 ODD 구역을 찾아 알려 준다. 노선의 구역이 비었거나 없는 구역이면 찾은 구역을 바로 넣는다
function RouteOddHint({ doc, up }) {
  const zones = [...context().registry.zones.values()];
  const m = zonesForRoute(doc, zones);
  const geo = JSON.stringify([doc.stops, doc.returnStops]);
  const valid = context().registry.zones.has(doc.odd);
  useEffect(() => {
    if (m?.best && !valid) up((d) => (d.odd = m.best.id));
  }, [geo, m?.best?.id, valid]);
  if (!m) return <span class="muted small">정류장을 찍으면 지나는 ODD 구역을 찾습니다.</span>;
  if (!m.best) {
    const p = m.partial[0];
    return <span class="v-warn">노선 전체를 담는 ODD 구역이 없습니다.{p ? ` 가장 많이 걸친 구역: ${p.zone.name} (${Math.round(p.ratio * 100)}%).` : ''} ‘ODD’ 메뉴에서 구역을 넓히거나 새로 그리세요.</span>;
  }
  if (m.best.id === doc.odd) return <span class="ok-text small">✓ 노선 전체가 ‘{m.best.name}’ 안에 있습니다{m.covering.length > 1 ? ` (이 노선을 담는 다른 구역: ${m.covering.slice(1).map((z) => z.name).join(', ')})` : ''}</span>;
  const cur = m.covering.find((z) => z.id === doc.odd);
  return (
    <span class={cur ? 'muted small' : 'v-warn'}>
      {cur ? `노선 전체를 담는 가장 작은 구역은 ‘${m.best.name}’입니다.` : `노선 일부가 ‘${context().registry.zones.get(doc.odd)?.name || doc.odd}’ 밖에 있습니다. 노선 전체를 담는 구역: ${m.best.name}.`}{' '}
      <button class="small" onClick={() => up((d) => (d.odd = m.best.id))}>
        ‘{m.best.name}’로 바꾸기
      </button>
    </span>
  );
}
