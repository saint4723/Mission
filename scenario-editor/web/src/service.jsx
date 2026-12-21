// 요청형 서비스 설정 (ServiceConfig): DRT와 배송로봇 배송. 운영 구역·시간과 승하차·배송 조건
import { useState } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Select, Chips, Time, issuesAt, setOrDelete } from './form.jsx';
import { edit, frameFor, mapIdOf, context } from './store.js';
import { MapOrigin } from './common.jsx';
import { DAYS, DAY_LABEL } from './rules.js';

const DAY_OPTS = DAYS.map((d) => [d, DAY_LABEL[d]]);
const TYPE_LABEL = { drt: '수요응답형 승객 운송 (DRT)', 'robot-delivery': '실외 배송로봇 배송' };

export function ServiceEditor({ file }) {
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

  const onMapClick = (lat, lon) => {
    const loc = frame.location(lat, lon);
    if (mode === 'area') {
      const at = selV === null ? area.length : selV + 1;
      up((d) => (d.area ||= []).splice(at, 0, loc));
      setSelV(at);
    } else if (mode === 'vstop') {
      const ids = new Set(stops.map((s) => s.id));
      let n = 1;
      while (ids.has(`V${String(n).padStart(2, '0')}`)) n++;
      up((d) => (d.drt.virtualStops ||= []).push({ id: `V${String(n).padStart(2, '0')}`, name: `가상 정류장 ${n}`, location: loc }));
    }
  };
  const points = [
    ...area.map((l, i) => ({ key: `a:${i}`, loc: l, label: String(i + 1), kind: 'vertex', draggable: true, selected: selV === i, title: '구역 꼭짓점' })),
    ...stops.map((s, i) => ({ key: `v:${i}`, loc: s.location, label: s.name || s.id, kind: 'vstop', draggable: true, title: s.id })),
    ...(!isDrt ? hubSites.map((s) => ({ key: `h:${s.id}`, loc: s.location, label: s.name || s.id, kind: hubs.includes(s.id) ? 'hub' : 'off', title: s.kind === 'robotBase' ? '눌러서 배송 거점으로 쓰기/빼기' : '차고지 (배송 거점으로 쓸 수 없음)' })) : []),
  ];
  const onDrag = (k, lat, lon) => {
    const [t, i] = k.split(':');
    up((d) => {
      if (t === 'a') d.area[Number(i)] = frame.location(lat, lon);
      if (t === 'v') d.drt.virtualStops[Number(i)].location = frame.location(lat, lon);
    });
  };
  const onContext = (k) => {
    const [t, i] = k.split(':');
    if (t === 'a') (up((d) => d.area.splice(Number(i), 1)), setSelV(null));
    if (t === 'v') up((d) => d.drt.virtualStops.splice(Number(i), 1));
  };
  const onPoint = (k) => {
    const [t, i] = k.split(':');
    if (t === 'a') setSelV(Number(i) === selV ? null : Number(i));
    if (t === 'h' && ctx.registry.sites.get(i)?.kind === 'robotBase') up((d) => (d.robotDelivery.hubs = hubs.includes(i) ? hubs.filter((h) => h !== i) : [...hubs, i]));
  };
  const hint = {
    area: `지도를 눌러 운영 구역 꼭짓점 추가${selV === null ? '' : ` (${selV + 1}번 뒤)`} · 끌어서 이동 · 우클릭 삭제`,
    vstop: '지도를 눌러 가상 정류장 추가 · 끌어서 이동 · 우클릭 삭제',
  }[mode] || (!isDrt ? '로봇 거점을 눌러 배송 거점으로 쓰거나 뺍니다' : '');

  const tplOpts = [...ctx.templateNames].sort();
  return (
    <div class="editor two-col">
      <div class="col-map">
        <div class="toolbar">
          <div class="seg">
            <button class={mode === 'area' ? 'on' : ''} onClick={() => setMode(mode === 'area' ? null : 'area')}>
              운영 구역 그리기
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
        <MapView frame={frame} fitKey={file.path} points={points} polygons={[{ locs: area, color: isDrt ? '#7c3aed' : '#059669' }]} onMapClick={onMapClick} onPointClick={onPoint} onPointDrag={onDrag} onPointContext={onContext} hint={hint} />
        {issuesAt(issues, 'area').map((i) => (
          <div class="err">운영 구역: {i.msg}</div>
        ))}
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        <section>
          <h3>{TYPE_LABEL[doc.serviceType] || doc.serviceType}</h3>
          <div class="grid">
            <Field label="서비스 id" issues={issuesAt(issues, 'metadata', 'id')}>
              <Text mono value={doc.metadata?.id} onChange={(v) => up((d) => (d.metadata.id = v))} />
            </Field>
            <Field label="이름">
              <Text value={doc.metadata?.title} onChange={(v) => up((d) => (d.metadata.title = v))} />
            </Field>
            <Field label="설명" wide>
              <Text value={doc.metadata?.description} onChange={(v) => up((d) => setOrDelete(d.metadata, 'description', v))} />
            </Field>
            <Field label="ODD 구역">
              <Text mono value={doc.odd} onChange={(v) => up((d) => setOrDelete(d, 'odd', v))} />
            </Field>
          </div>
        </section>
        <section>
          <h3>
            운영 시간
            <button class="small" onClick={() => up((d) => (d.hours ||= []).push({ days: ['sat', 'sun'], from: '09:00', to: '18:00' }))}>
              + 시간대
            </button>
          </h3>
          {(doc.hours || []).map((h, i) => (
            <div class={`hours-row${issuesAt(issues, 'hours', i).length ? ' bad' : ''}`}>
              <Chips value={h.days} options={DAY_OPTS} onChange={(v) => up((d) => (d.hours[i].days = v))} />
              <Time value={h.from} onChange={(v) => up((d) => (d.hours[i].from = v))} />
              <span>~</span>
              <Time value={h.to} onChange={(v) => up((d) => (d.hours[i].to = v))} />
              <button class="icon danger" title="삭제" onClick={() => up((d) => d.hours.splice(i, 1))}>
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
        </section>
        {isDrt ? <DrtForm doc={doc} up={up} issues={issues} tplOpts={tplOpts} /> : <RobotForm doc={doc} up={up} issues={issues} tplOpts={tplOpts} hubSites={hubSites} />}
      </div>
    </div>
  );
}

function DrtForm({ doc, up, issues, tplOpts }) {
  const drt = doc.drt || {};
  const set = (k, v) => up((d) => setOrDelete(d.drt, k, v));
  return (
    <>
      <section>
        <h3>승하차와 배차 조건</h3>
        <div class="grid">
          <Field label="승하차 방식" wide>
            <Select
              value={drt.pickupMode}
              options={[
                ['virtualStops', '가상 정류장에서만 승하차'],
                ['doorToDoor', '구역 안 어디서나 (문 앞)'],
              ]}
              onChange={(v) => set('pickupMode', v)}
            />
          </Field>
          <Field label="최대 대기(분)" hint="요청 후 탑승까지">
            <Num integer min={1} value={drt.maxWaitMin} onChange={(v) => set('maxWaitMin', v)} />
          </Field>
          <Field label="최대 우회(분)" hint="직행 대비">
            <Num integer min={0} value={drt.maxDetourMin} onChange={(v) => set('maxDetourMin', v)} />
          </Field>
          <Field label="사전 예약(분)" hint="0이면 즉시 호출만">
            <Num integer min={0} allowEmpty value={drt.advanceBookingMin} onChange={(v) => set('advanceBookingMin', v)} />
          </Field>
          <Field label="요청당 최대 인원">
            <Num integer min={1} allowEmpty value={drt.maxPartySize} onChange={(v) => set('maxPartySize', v)} />
          </Field>
          <Field label="임무 템플릿" issues={issuesAt(issues, 'drt', 'template')}>
            <Select value={drt.template || 'drt-trip'} options={tplOpts} onChange={(v) => set('template', v)} />
          </Field>
        </div>
      </section>
      {drt.pickupMode === 'virtualStops' && (
        <section>
          <h3>가상 정류장</h3>
          {issuesAt(issues, 'drt', 'virtualStops').map((i) => (
            <div class="err">{i.msg}</div>
          ))}
          <table class="tbl">
            <thead>
              <tr>
                <th>id</th>
                <th>이름</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {(drt.virtualStops || []).map((s, i) => (
                <tr>
                  <td>
                    <Text mono value={s.id} onChange={(v) => up((d) => (d.drt.virtualStops[i].id = v))} />
                  </td>
                  <td>
                    <Text value={s.name} onChange={(v) => up((d) => (d.drt.virtualStops[i].name = v))} />
                  </td>
                  <td class="row-btns">
                    <button class="icon danger" onClick={() => up((d) => d.drt.virtualStops.splice(i, 1))}>
                      ✕
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
    </>
  );
}

function RobotForm({ doc, up, issues, tplOpts, hubSites }) {
  const rd = doc.robotDelivery || {};
  const set = (k, v) => up((d) => setOrDelete(d.robotDelivery, k, v));
  const bases = hubSites.filter((s) => s.kind === 'robotBase');
  return (
    <section>
      <h3>배송 조건</h3>
      <div class="grid">
        <Field label="배송 거점" wide hint="차량 등록의 로봇 거점. 지도에서 눌러도 됩니다" issues={issuesAt(issues, 'robotDelivery', 'hubs')}>
          <Chips value={rd.hubs || []} options={bases.map((s) => [s.id, s.name || s.id])} onChange={(v) => (up((d) => (d.robotDelivery.hubs = v)))} />
          {!bases.length && <span class="muted">차량 등록에 로봇 거점이 없습니다. ‘차량·로봇 등록’에서 먼저 추가하세요.</span>}
        </Field>
        <Field label="최대 무게(kg)">
          <Num min={0.1} value={rd.maxWeightKg} onChange={(v) => set('maxWeightKg', v)} />
        </Field>
        <Field label="화물 크기">
          <Chips value={rd.sizes || []} options={['S', 'M', 'L']} onChange={(v) => (up((d) => (d.robotDelivery.sizes = v)))} />
        </Field>
        <Field label="온도">
          <Chips
            value={rd.temperatures || []}
            options={[
              ['ambient', '상온'],
              ['chilled', '냉장'],
              ['frozen', '냉동'],
            ]}
            onChange={(v) => set('temperatures', v)}
          />
        </Field>
        <Field label="수령인 인증" hint="무인증 수령은 허용하지 않습니다">
          <Chips
            value={rd.handoverMethods || []}
            options={[
              ['pin', 'PIN'],
              ['qr', 'QR'],
            ]}
            onChange={(v) => (up((d) => (d.robotDelivery.handoverMethods = v)))}
          />
        </Field>
        <Field label="수령 대기(분)" hint="지나면 픽업지로 반송">
          <Num integer min={1} allowEmpty value={rd.handoverWaitMin} onChange={(v) => set('handoverWaitMin', v)} />
        </Field>
        <Field label="임무 템플릿" issues={issuesAt(issues, 'robotDelivery', 'template')}>
          <Select value={rd.template || 'robot-parcel-delivery'} options={tplOpts} onChange={(v) => set('template', v)} />
        </Field>
      </div>
    </section>
  );
}
