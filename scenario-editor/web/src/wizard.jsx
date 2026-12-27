// 서비스 단계별 설정: 유형마다 5단계. 왼쪽은 큰 지도, 오른쪽은 지금 단계의 입력만 보인다.
// PBV 노선: 노선 / 운행 시간·배차 간격 / 정원·차고지 / 차량 할당 / 확인
// 호출형 DRT: 운행 구역·정차 금지 구역 / 운영 시간 / 호출 조건 / 차량 할당 / 확인
// 배송로봇: 배송 구역·거점 / 운영 시간 / 배송 조건·인증 / 로봇 할당 / 확인
// 연계 배송: 배송 구역·중계거점 / 운영 시간 / 환적 방식·배송 조건 / 차량·로봇 할당 / 확인
import { useState, useEffect } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Select, Chips, Time, PickCard, issuesAt, setOrDelete } from './form.jsx';
import { state, edit, addDoc, frameFor, mapIdOf, context } from './store.js';
import { ServiceMap, HoursEditor, oddPolygons, DAY_OPTS, useDraw } from './service.jsx';
import { OddNeedFields, oddText } from './odd.jsx';
import { pathOf } from './pbv.jsx';
import { zonesForRoute, zonesForArea } from './oddmatch.js';
import { MapOrigin } from './common.jsx';
import { DepotPick, BasePick, addDepot, homesOf, homesText, isUnsavedSite, moveSite, residentsText, siteFileOf } from './sites.jsx';
import { newRoute, newAssignment } from './newdocs.js';
import { DAYS, DAY_LABEL, KIND_OF_SERVICE_TYPE, DEFAULT_TEMPLATE, BLOCK, SERVICE_NEEDS, METHOD_LABEL, TIME_LABEL, WEATHER_LABEL, minutes, slots, oddGaps, methodFits, methodHubText, trunkGap } from './rules.js';
import { saveAll } from './save.js';
import { CrewNote, crewOf, shortBy } from './crewui.jsx';

export const TYPE_INFO = {
  'pbv-route': { label: 'PBV 노선', long: 'PBV 노선 서비스', cls: 'pbv', agentWord: '차량', desc: '저장한 노선을 시간표대로 반복 운행합니다. 플랫폼이 날마다 운행 임무를 만듭니다.', steps: ['노선', '운행 시간·배차 간격', '정원·차고지', '차량 할당', '확인'] },
  drt: { label: '호출형', long: '호출형 승객 운송 (DRT, 합승 없음)', cls: 'drt', agentWord: '차량', desc: '승객이 부르면 한 팀만 태워 승객이 고른 승차점에서 하차점까지 갑니다. 요청이 없으면 차량은 대기합니다.', steps: ['운행 구역·정차 금지 구역', '운영 시간', '호출 조건', '차량 할당', '확인'] },
  'robot-delivery': { label: '배송로봇', long: '실외 배송로봇 배송', cls: 'robot', agentWord: '로봇', desc: '주문이 들어오면 거점에서 로봇이 출발해 건물 출입구까지 배송합니다.', steps: ['배송 구역·거점', '운영 시간', '배송 조건·인증', '로봇 할당', '확인'] },
  'pbv-delivery': { label: 'PBV 화물', long: 'PBV 화물 배송', cls: 'cargo', agentWord: '차량', desc: '보내는 사람에게서 받는 사람에게 PBV가 화물을 바로 나릅니다. 화물 구획이 여럿인 차량은 여러 배송을 함께 싣습니다.', steps: ['운행 구역·정차 금지 구역', '운영 시간', '배송 조건·인증', '차량 할당', '확인'] },
  'relay-delivery': { label: '연계', long: 'PBV와 배송로봇 연계 배송', cls: 'relay', agentWord: '차량·로봇', desc: '로봇이 가기 먼 거리를 PBV가 중계거점 사이로 나르고, 문 앞까지는 로봇이 배송합니다.', steps: ['배송 구역·중계거점', '운영 시간', '환적 방식·배송 조건', '차량·로봇 할당', '확인'] },
};

const TYPE_WORD = { pbv: 'PBV', robot: '배송로봇' };
// 환적 방식마다 차종별로 필요한 능력 (templates/의 연계 템플릿 requires와 같게 유지한다)
const METHOD_NEEDS = {
  staffManual: { pbv: ['cargo.carry', 'cargo.lock', 'cargo.unload'], robot: ['cargo.carry', 'cargo.lock', 'cargo.unload'] },
  lockerVia: { pbv: ['cargo.carry', 'cargo.lock', 'cargo.unload'], robot: ['cargo.carry', 'cargo.lock', 'cargo.unload'] },
  robotBoarding: { pbv: ['robot.carry'], robot: ['cargo.carry', 'cargo.lock', 'cargo.unload', 'transit.board'] },
};
const lacks = (a, caps) => caps.filter((c) => !(a.capabilities || []).includes(c));

const fmt = (m) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`;
const dayText = (days) => {
  const d = days || DAYS;
  if (d.length === 7) return '매일';
  if (d.join() === 'mon,tue,wed,thu,fri') return '평일';
  if (d.join() === 'sat,sun') return '주말';
  return d.map((x) => DAY_LABEL[x]).join('·');
};
export const hoursText = (hours) => (hours || []).map((h) => `${dayText(h.days)} ${h.from}~${h.to}`).join(' · ');

// 이 서비스에 배정된 차량들 (모든 할당 파일)
export function assignedAgents(id, type) {
  const kind = KIND_OF_SERVICE_TYPE[type];
  const out = new Set();
  for (const f of state.files) if (f.doc?.kind === 'Assignment') for (const e of f.doc.entries || []) if (e.service?.kind === kind && e.service?.ref === id) for (const a of e.agents || []) out.add(a);
  return [...out];
}

// 할당 파일에서 이 서비스 항목의 검증 오류
export function assignmentIssues(doc) {
  const kind = KIND_OF_SERVICE_TYPE[doc.serviceType];
  return state.files.filter((x) => x.doc?.kind === 'Assignment').flatMap((x) => (x.doc.entries || []).flatMap((e, i) => (e.service?.kind === kind && e.service?.ref === doc.metadata?.id ? issuesAt(x.issues, 'entries', i) : [])));
}

// 검증 오류가 어느 단계의 것인지
function stepOf(path) {
  const [a, b] = path;
  if (a === 'metadata' || a === 'odd' || a === 'area' || a === 'serviceType') return 0;
  if (a === 'hours') return 1;
  if (a === 'pbvRoute') return b === 'route' ? 0 : b === 'headwayMin' ? 1 : b === 'template' ? 4 : 2;
  if (a === 'drt' || a === 'pbvDelivery') return b === 'noStopZones' ? 0 : b === 'template' ? 4 : 2;
  if (a === 'relayDelivery') return b === 'relayHubs' || b === 'trunkRoutes' ? 0 : 2;
  if (a === 'robotDelivery') return b === 'hubs' || b === 'stores' || b === 'lockers' ? 0 : b === 'template' ? 4 : 2;
  return 4;
}

// 서비스 카드에 보일 단계별 완료 여부와 상태
export function serviceStatus(f) {
  const doc = f.doc;
  const info = TYPE_INFO[doc.serviceType];
  const ctx = context();
  const bad = new Set(f.issues.map((i) => stepOf(i.path)));
  const agents = assignedAgents(doc.metadata?.id, doc.serviceType);
  const assignIssues = assignmentIssues(doc);
  if (assignIssues.length) bad.add(3);
  let first;
  if (doc.serviceType === 'pbv-route') first = !!ctx.registry.routes.get(doc.pbvRoute?.route);
  else if (doc.serviceType === 'drt' || doc.serviceType === 'pbv-delivery') first = (doc.area || []).length >= 3;
  else if (doc.serviceType === 'relay-delivery') first = (doc.area || []).length >= 3 && (doc.relayDelivery?.relayHubs || []).length > 0;
  else first = (doc.area || []).length >= 3 && (doc.robotDelivery?.hubs || []).length > 0;
  const labels = { 'pbv-route': ['노선', '운행 시간', '차량 조건'], drt: ['구역', '운영 시간', '호출 조건'], 'robot-delivery': ['구역', '운영 시간', '배송 조건'], 'pbv-delivery': ['구역', '운영 시간', '배송 조건'], 'relay-delivery': ['구역·거점', '운영 시간', '환적·배송 조건'] }[doc.serviceType];
  // 종류마다 한 대는 있어야 한다 (연계는 PBV와 로봇 둘 다)
  const lack = Object.keys(SERVICE_NEEDS[KIND_OF_SERVICE_TYPE[doc.serviceType]]).filter((t) => !agents.some((id) => ctx.registry.agents.get(id)?.type === t));
  const lackWord = !agents.length || lack.length > 1 ? info.agentWord : TYPE_WORD[lack[0]];
  const short = agents.length ? shortBy(crewOf(doc)) : 0; // 배차 간격에 모자라는 차량 수
  const checks = [
    { label: labels[0], ok: first && !bad.has(0) },
    { label: labels[1], ok: (doc.hours || []).length > 0 && !bad.has(1) },
    { label: labels[2], ok: !bad.has(2) },
    { label: info.agentWord, ok: agents.length > 0 && !lack.length && !short && !bad.has(3) },
  ];
  const n = f.issues.length + assignIssues.length;
  const badge = n ? { text: `확인 필요 ${n}건`, cls: 'bad' } : !agents.length || lack.length ? { text: `${lackWord} 미할당`, cls: 'warn' } : short ? { text: `차량 ${short}대 모자람`, cls: 'warn' } : checks.every((c) => c.ok) ? { text: '설정 완료', cls: 'ok' } : { text: '설정 중', cls: 'warn' };
  return { checks, badge, agents };
}

export function ServiceWizard({ path, step, setStep, onClose, onOpenRoute, onOpenRelay, onOpenSite, onShowFile }) {
  const f = state.files.find((x) => x.path === path);
  if (!f || !f.doc || f.doc.kind !== 'ServiceConfig' || !TYPE_INFO[f.doc.serviceType]) {
    return (
      <div class="pad">
        <p>서비스 파일을 찾지 못했습니다.</p>
        <button onClick={onClose}>서비스 목록으로</button>
      </div>
    );
  }
  const doc = f.doc;
  const info = TYPE_INFO[doc.serviceType];
  const badSteps = new Set(f.issues.map((i) => stepOf(i.path)));
  if (assignmentIssues(doc).length) badSteps.add(3);
  const short = shortBy(crewOf(doc)) > 0;
  const last = info.steps.length - 1;
  const related = relatedPaths(f);
  return <WizardBody f={f} step={step} setStep={setStep} onClose={onClose} onOpenRoute={onOpenRoute} onOpenRelay={onOpenRelay} onOpenSite={onOpenSite} onShowFile={onShowFile} info={info} badSteps={badSteps} short={short} last={last} related={related} key={f.path} />;
}

function WizardBody({ f, step, setStep, onClose, onOpenRoute, onOpenRelay, onOpenSite, onShowFile, info, badSteps, short, last, related }) {
  const doc = f.doc;
  const draw = useDraw(doc);
  const [placing, setPlacing] = useState(false); // 새 차고지를 지도에 찍는 중
  useEffect(() => setPlacing(false), [step]);
  return (
    <div class="wizard">
      <div class="wiz-head">
        <button onClick={onClose}>← 서비스 목록</button>
        <span class={`tbadge ${info.cls}`}>{info.label}</span>
        <b class="wiz-title">{doc.metadata?.title || doc.metadata?.id}</b>
        <ol class="stepper">
          {info.steps.map((s, i) => (
            <li>
              <button class={`${i === step ? 'on' : ''}${i < step ? ' done' : ''}`} onClick={() => setStep(i)} aria-current={i === step ? 'step' : undefined}>
                <span class="num">{i + 1}</span>
                {s}
                {badSteps.has(i) && <span class="dot bad" title="확인할 오류가 있음" />}
                {i === 3 && short && !badSteps.has(i) && <span class="dot warn" title="배차 간격에 비해 차량이 모자람" />}
              </button>
            </li>
          ))}
        </ol>
      </div>
      <div class="wiz-body two-col">
        {doc.serviceType === 'pbv-route' ? <RouteMap svc={f} picking={step === 2} placing={placing} setPlacing={setPlacing} onOpenSite={onOpenSite} /> : <ServiceMap file={f} editable={step === 0} draw={draw} onOpenSite={onOpenSite} key={`${f.path}:${step === 0}`} />}
        <div class="col-form wiz-panel">
          <h2 class="step-title">
            {step + 1}. {info.steps[step]}
          </h2>
          <StepBody f={f} step={step} onOpenRoute={onOpenRoute} onOpenRelay={onOpenRelay} onOpenSite={onOpenSite} onShowFile={onShowFile} setStep={setStep} draw={draw} placing={placing} setPlacing={setPlacing} />
          <div class="wiz-foot">
            <button disabled={step === 0} onClick={() => setStep(step - 1)}>
              이전
            </button>
            <span class="grow" />
            {step < last ? (
              <button class="accent" onClick={() => setStep(step + 1)}>
                다음: {info.steps[step + 1]}
              </button>
            ) : (
              <button class="accent" onClick={() => saveAll(related)}>
                저장
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

// 이 서비스와 함께 바뀌는 파일: 서비스, 노선, 할당, 새로 추가한 차고지가 든 차량 등록
function relatedPaths(f) {
  const doc = f.doc;
  const out = [f.path];
  const depot = doc.pbvRoute?.depot;
  if (depot && isUnsavedSite(depot)) out.push(siteFileOf(depot).path);
  for (const x of state.files) {
    if (doc.serviceType === 'pbv-route' && x.doc?.kind === 'Route' && x.doc.metadata?.id === doc.pbvRoute?.route) out.push(x.path);
    if (x.doc?.kind === 'Assignment' && (x.doc.entries || []).some((e) => e.service?.ref === doc.metadata?.id)) out.push(x.path);
  }
  return out;
}

function routeFileOf(id) {
  return state.files.find((x) => x.doc?.kind === 'Route' && x.doc.metadata?.id === id) || null;
}

// PBV 노선 서비스의 지도: 노선과 차고지를 보여 준다 (노선 편집은 ‘노선’ 화면에서)
// picking이면 모든 차고지를 보이고 눌러서 고르거나 새로 찍는다
function RouteMap({ svc, picking, placing, setPlacing, onOpenSite }) {
  const ctx = context();
  const rf = routeFileOf(svc.doc.pbvRoute?.route);
  const route = rf?.doc;
  const mapId = route ? mapIdOf(route) : 'demo-map';
  const frame = frameFor(mapId);
  const stops = route?.stops || [];
  const lines = route ? [{ locs: pathOf(stops), color: '#1d4ed8' }] : [];
  if (route?.returnStops) lines.push({ locs: pathOf(route.returnStops), color: '#d97706', dash: '6 6' });
  const agentIds = assignedAgents(svc.doc.metadata?.id, svc.doc.serviceType);
  const chosen = svc.doc.pbvRoute?.depot;
  // 실제로 쓰는 차고지: 고른 곳, 고르지 않았으면 배정한 차량들의 소속 차고지
  const used = new Set(chosen ? [chosen] : homesOf(agentIds).map((h) => h.home));
  const depots = [...ctx.registry.sites.values()].filter((s) => used.has(s.id) || (picking && s.kind === 'depot'));
  if (stops[0]) for (const s of depots) if (used.has(s.id)) lines.push({ locs: [s.location, stops[0].location], color: '#334155', dash: '2 7', weight: 2 });
  const pick = (id) => edit((d) => (d.pbvRoute.depot = id), svc.path);
  const points = [
    ...stops.map((s, i) => ({ key: `s:${i}`, loc: s.location, label: String(i + 1), kind: 'stop', title: s.name })),
    ...depots.map((s) => ({
      key: `d:${s.id}`,
      loc: s.location,
      label: s.name || s.id,
      kind: used.has(s.id) ? 'depot' : 'off',
      selected: picking && s.id === chosen,
      draggable: picking && s.id === chosen && isUnsavedSite(s.id),
      title: `${residentsText(s.id)}${picking ? ' · 눌러서 출발·복귀 차고지로 정하기' : ''}`,
    })),
  ];
  return (
    <div class="col-map">
      <MapView
        frame={frame}
        fitKey={`${svc.path}:${route?.metadata?.id}:${picking}`}
        points={points}
        lines={lines}
        polygons={oddPolygons(svc.doc.odd, ctx)}
        placing={placing}
        onMapClick={(lat, lon) => {
          if (!placing) return;
          pick(addDepot(frame.location(lat, lon), agentIds));
          setPlacing(false);
        }}
        onPointClick={(k) => picking && k.startsWith('d:') && pick(k.slice(2))}
        onPointContext={(k) => k.startsWith('d:') && onOpenSite(k.slice(2))}
        onPointDrag={(k, lat, lon) => moveSite(k.slice(2), frame.location(lat, lon))}
        hint={placing ? '지도를 눌러 새 차고지 위치 지정' : picking ? '차고지를 누르면 출발·복귀 차고지로 정하고, 우클릭하면 위치·이름을 고치러 갑니다' : route ? '' : '노선을 고르면 지도에 보입니다'}
      />
      <MapOrigin mapId={mapId} />
    </div>
  );
}

function StepBody({ f, step, onOpenRoute, onOpenRelay, onOpenSite, onShowFile, setStep, draw, placing, setPlacing }) {
  const doc = f.doc;
  const up = (fn) => edit(fn, f.path);
  const issues = f.issues;
  const t = doc.serviceType;
  if (step === 3) return <VehicleStep f={f} />;
  if (step === 4) return <ReviewStep f={f} onShowFile={onShowFile} />;
  if (step === 1) {
    return (
      <>
        <p class="muted">{t === 'pbv-route' ? '요일별로 첫차와 막차 출발 시각을 정합니다. 평일과 주말을 다르게 하려면 줄을 추가하세요.' : '요일별로 서비스를 운영하는 시간을 정합니다.'}</p>
        <HoursEditor file={f} pbv={t === 'pbv-route'} />
        {t === 'pbv-route' && (
          <div class="grid gap-top">
            <Field label="배차 간격(분)" issues={issuesAt(issues, 'pbvRoute', 'headwayMin')}>
              <Num integer min={1} value={doc.pbvRoute.headwayMin} onChange={(v) => up((d) => (d.pbvRoute.headwayMin = v))} />
            </Field>
            <Field label="하루 운행 횟수">
              <span>
                {(doc.hours || [])
                  .map((h) => {
                    const n = minutes(h.to) > minutes(h.from) ? Math.floor((minutes(h.to) - minutes(h.from)) / doc.pbvRoute.headwayMin) + 1 : 0;
                    return `${dayText(h.days)} ${n}회`;
                  })
                  .join(' · ')}
              </span>
            </Field>
          </div>
        )}
        {t === 'pbv-route' && <CrewNote doc={doc} dayText={dayText} onAssign={() => setStep(3)} />}
      </>
    );
  }
  if (step === 0) {
    return (
      <>
        <Field label="서비스 이름" issues={issuesAt(issues, 'metadata', 'title')}>
          <Text value={doc.metadata?.title} onChange={(v) => up((d) => (d.metadata.title = v))} />
        </Field>
        {t === 'pbv-route' && <PbvRouteStep f={f} onOpenRoute={onOpenRoute} />}
        {(t === 'drt' || t === 'pbv-delivery') && <RoadAreaStep f={f} draw={draw} />}
        {t === 'robot-delivery' && <RobotAreaStep f={f} draw={draw} onOpenSite={onOpenSite} />}
        {t === 'relay-delivery' && <RelayAreaStep f={f} onOpenRelay={onOpenRelay} />}
        <h3 class="sub">서비스 ODD</h3>
        <ServiceOddHint f={f} />
        <OddNeedFields odd={doc.odd} issues={issuesAt(issues, 'odd')} onChange={(v) => up((d) => setOrDelete(d, 'odd', v))} />
      </>
    );
  }
  // step 2
  if (t === 'pbv-route') return <PbvVehicleRules f={f} onOpenSite={onOpenSite} placing={placing} setPlacing={setPlacing} />;
  if (t === 'drt') return <DrtRules f={f} />;
  if (t === 'relay-delivery') return <RelayRules f={f} />;
  return <CargoRules f={f} block={BLOCK[t]} />;
}

// 노선·운행 구역이 드는 ODD 구역을 찾아 서비스 ODD에 넣도록 제안한다
function ServiceOddHint({ f }) {
  const doc = f.doc;
  const up = (fn) => edit(fn, f.path);
  const ctx = context();
  if (doc.serviceType === 'relay-delivery') return <RelayOddHint f={f} />;
  const zones = [...ctx.registry.zones.values()];
  let need = null;
  let why = '';
  let partial = null;
  if (doc.serviceType === 'pbv-route') {
    const route = ctx.registry.routes.get(doc.pbvRoute?.route);
    if (!route) return null;
    const m = zonesForRoute(route, zones);
    need = ctx.registry.zones.get(route.odd) || m?.best;
    why = '노선이 지나는 구역';
    partial = !need && m?.partial[0];
  } else {
    const m = zonesForArea(doc.area, zones, doc.serviceType === 'robot-delivery' ? 'walk' : 'road');
    if (!m) return <p class="muted small">운행 구역을 그리면 그 구역을 담는 ODD 구역을 찾아 드립니다.</p>;
    need = m.best;
    why = '운행 구역을 모두 담는 구역';
    partial = !need && m.partial[0];
  }
  if (!need) return <p class="v-warn">{why}을 ODD 구역 중에서 찾지 못했습니다.{partial ? ` 가장 많이 걸친 구역: ${partial.zone.name} (${Math.round(partial.ratio * 100)}%).` : ''} ‘ODD’ 메뉴에서 구역을 넓히거나 새로 그리세요.</p>;
  const has = (doc.odd?.zones || []).includes(need.id);
  if (has) return <p class="ok-text small">✓ {why} ‘{need.name}’이 서비스 ODD에 들어 있습니다.</p>;
  return (
    <p class="warn-box">
      {why}은 ‘{need.name}’입니다.{' '}
      <button class="small accent" onClick={() => up((d) => ((d.odd ||= { zones: [] }).zones = [...new Set([...(d.odd.zones || []), need.id])]))}>
        서비스 ODD에 넣기
      </button>
    </p>
  );
}

// 연계 배송: 플랫폼은 거점의 차도·보도 구역이 모두 서비스 ODD에 있는 중계거점만 쓴다
function RelayOddHint({ f }) {
  const doc = f.doc;
  const ctx = context();
  const hubs = (doc.relayDelivery.relayHubs || []).map((h) => ctx.registry.relayHubs.get(h)).filter(Boolean);
  if (!hubs.length) return <p class="muted small">중계거점을 고르면 그 거점에 필요한 ODD 구역을 찾아 드립니다.</p>;
  const name = (z) => ctx.registry.zones.get(z)?.name || z;
  const need = [...new Set(hubs.flatMap((h) => [h.roadZone, h.sidewalkZone]))];
  const unknown = need.filter((z) => !ctx.registry.zones.has(z));
  const missing = need.filter((z) => ctx.registry.zones.has(z) && !(doc.odd?.zones || []).includes(z));
  const split = new Set(hubs.map((h) => `${h.roadZone}/${h.sidewalkZone}`)).size > 1;
  return (
    <>
      {unknown.length > 0 && <p class="v-warn">중계거점의 구역이 ODD 목록에 없습니다 ({unknown.join(', ')}). ‘ODD’ 메뉴에서 먼저 만드세요.</p>}
      {split && <p class="v-warn">고른 중계거점들의 차도·보도 구역이 서로 다릅니다. 플랫폼은 구역이 같은 거점끼리만 잇습니다.</p>}
      {missing.length > 0 ? (
        <p class="warn-box">
          중계거점에 필요한 구역 {missing.map((z) => `‘${name(z)}’`).join(', ')}이 서비스 ODD에 없습니다. 없으면 플랫폼이 그 거점을 쓰지 않습니다.{' '}
          <button class="small accent" onClick={() => edit((d) => ((d.odd ||= { zones: [] }).zones = [...new Set([...(d.odd.zones || []), ...missing])]), f.path)}>
            서비스 ODD에 넣기
          </button>
        </p>
      ) : (
        !unknown.length && <p class="ok-text small">✓ 중계거점의 차도·보도 구역이 서비스 ODD에 모두 들어 있습니다.</p>
      )}
    </>
  );
}

function PbvRouteStep({ f, onOpenRoute }) {
  const doc = f.doc;
  const up = (fn) => edit(fn, f.path);
  const ctx = context();
  const routes = [...ctx.registry.routes.values()];
  const route = ctx.registry.routes.get(doc.pbvRoute.route);
  const drawNew = () => {
    const taken = new Set(state.files.map((x) => x.doc?.metadata?.id).filter(Boolean));
    const r = newRoute(taken);
    const keep = state.active;
    addDoc(r, '# PBV 노선 (서비스 에디터에서 만듦)');
    state.active = keep;
    up((d) => (d.pbvRoute.route = r.metadata.id));
    onOpenRoute(r.metadata.id);
  };
  return (
    <>
      <Field label="운행할 노선" hint="노선은 따로 저장해 두고 여러 서비스에서 다시 씁니다" issues={issuesAt(f.issues, 'pbvRoute', 'route')}>
        <Select value={doc.pbvRoute.route} options={routes.map((r) => [r.metadata.id, `${r.metadata.title || r.metadata.id} · 정류장 ${(r.stops || []).length}개`])} placeholder="노선 선택" onChange={(v) => up((d) => (d.pbvRoute.route = v))} />
      </Field>
      <div class="btn-row">
        <button disabled={!route} onClick={() => onOpenRoute(doc.pbvRoute.route)}>
          노선 편집
        </button>
        <button onClick={drawNew}>+ 새 노선 그리기</button>
      </div>
      {route && (
        <p class="muted small">
          {route.shape === 'round-trip' ? '왕복' : route.shape === 'loop' ? '순환' : '편도'} · 정류장 {(route.stops || []).map((s) => s.name).join(' → ')} · 노선 ODD 구역 {context().registry.zones.get(route.odd)?.name || route.odd}
        </p>
      )}
    </>
  );
}

// 차도에 서는 PBV 서비스(호출형, PBV 화물)의 운행 구역과 정차 금지 구역
function RoadAreaStep({ f, draw }) {
  const doc = f.doc;
  const block = BLOCK[doc.serviceType];
  const up = (fn) => edit(fn, f.path);
  const zones = doc[block].noStopZones || [];
  const drawing = draw.mode === 'nostop';
  const startNew = () => (draw.setMode('nostop'), draw.setSelZ(null));
  return (
    <>
      <div class="btn-row">
        <button class={draw.mode === 'area' ? 'on' : ''} onClick={() => draw.setMode(draw.mode === 'area' ? null : 'area')}>
          {(doc.area || []).length >= 3 ? '운행 구역 고치기' : '운행 구역 그리기'}
        </button>
        <span class="muted small">{(doc.area || []).length >= 3 ? `꼭짓점 ${(doc.area || []).length}개` : '지도에서 꼭짓점을 3개 이상 찍으세요'}</span>
      </div>
      <p class="muted small">{block === 'drt' ? '승객은 운행 구역 안 어디서나 호출하고 내릴 수 있습니다.' : '보내는 곳과 받는 곳이 모두 이 구역 안이어야 합니다.'}</p>
      <h3 class="sub">정차 금지 구역</h3>
      <p class="muted small">교차로, 버스 정류장, 공사 구간처럼 차를 세우면 안 되는 곳입니다. 플랫폼은 이 안의 승차점을 추천하지 않습니다.</p>
      {issuesAt(f.issues, block, 'noStopZones').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      {zones.length > 0 && (
        <table class="tbl">
          <thead>
            <tr>
              <th>이름</th>
              <th>꼭짓점</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {zones.map((z, i) => (
              <tr class={drawing && draw.selZ === i ? 'sel' : ''}>
                <td>
                  <Text value={z.name} onChange={(v) => up((d) => (d[block].noStopZones[i].name = v))} />
                </td>
                <td class={`c${(z.area || []).length < 3 ? ' err' : ''}`}>{(z.area || []).length}</td>
                <td class="row-btns">
                  <button class="small" onClick={() => (draw.setMode('nostop'), draw.setSelZ(i))}>
                    고치기
                  </button>
                  <button class="icon danger" aria-label="정차 금지 구역 삭제" onClick={() => (up((d) => (d[block].noStopZones.splice(i, 1), !d[block].noStopZones.length && delete d[block].noStopZones)), draw.setSelZ(null))}>
                    ✕
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {drawing ? (
        <div class="draw-box">
          <b>{draw.selZ === null || !zones[draw.selZ] ? '왼쪽 지도를 눌러 첫 꼭짓점을 찍으세요' : `‘${zones[draw.selZ].name}’: 지도를 눌러 꼭짓점을 더 찍으세요 (3개 이상)`}</b>
          <span class="btn-row">
            {draw.selZ !== null && zones[draw.selZ] && <button onClick={startNew}>다른 구역 새로 그리기</button>}
            <button class="accent" onClick={() => (draw.setMode(null), draw.setSelZ(null))}>
              그리기 끝
            </button>
          </span>
        </div>
      ) : (
        <button onClick={startNew}>+ 정차 금지 구역 추가</button>
      )}
    </>
  );
}

function RobotAreaStep({ f, draw, onOpenSite }) {
  const doc = f.doc;
  const up = (fn) => edit(fn, f.path);
  const bases = [...context().registry.sites.values()].filter((s) => s.kind === 'robotBase');
  const stores = doc.robotDelivery.stores || [];
  const lockers = [...context().registry.lockers.values()];
  const used = doc.robotDelivery.lockers || [];
  const toggle = (id) => up((d) => setOrDelete(d.robotDelivery, 'lockers', used.includes(id) ? used.filter((l) => l !== id) : [...used, id]));
  return (
    <>
      <p class="muted small">왼쪽 지도에서 ‘운행 구역 그리기’로 배송 구역을 그립니다. 로봇 거점을 누르면 배송 거점으로 쓰거나 뺍니다.</p>
      <h3 class="sub">배송 거점</h3>
      <BasePick onOpenSite={onOpenSite} value={doc.robotDelivery.hubs || []} area={doc.area} onChange={(v) => up((d) => (d.robotDelivery.hubs = v))} />
      {!bases.length && <p class="warn-box">로봇 거점이 없습니다. ‘차량·로봇’ 메뉴에서 먼저 추가하세요.</p>}
      {issuesAt(f.issues, 'robotDelivery', 'hubs').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      <h3 class="sub">가맹점</h3>
      <p class="muted small">고객이 주문할 수 있는 가게입니다. 주문이 들어오면 가맹점이 받아들인 뒤에 로봇이 갑니다. 가게 주문을 받지 않으면 비워 두세요.</p>
      {issuesAt(f.issues, 'robotDelivery', 'stores').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      {stores.length > 0 && (
        <table class="tbl">
          <thead>
            <tr>
              <th>이름</th>
              <th>조리 시간(분)</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {stores.map((s, i) => (
              <tr key={s.id}>
                <td>
                  <Text value={s.name} onChange={(v) => up((d) => (d.robotDelivery.stores[i].name = v))} />
                </td>
                <td>
                  <Num integer min={0} max={180} value={s.cookMin ?? 15} onChange={(v) => up((d) => (d.robotDelivery.stores[i].cookMin = v))} />
                </td>
                <td class="row-btns">
                  <button class="icon danger" aria-label={`${s.name} 삭제`} onClick={() => up((d) => (d.robotDelivery.stores.splice(i, 1), !d.robotDelivery.stores.length && delete d.robotDelivery.stores))}>
                    ✕
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <button class={draw.mode === 'store' ? 'on' : ''} onClick={() => draw.setMode(draw.mode === 'store' ? null : 'store')}>
        {draw.mode === 'store' ? '왼쪽 지도에서 가게 위치를 누르세요 (취소)' : '+ 가맹점 추가'}
      </button>
      <h3 class="sub">무인보관함</h3>
      <p class="muted small">보내는 분이 물품을 맡기고 받는 분이 찾아가는 곳입니다. 문 앞 배송만 하면 고르지 마세요. 보관함은 ‘중계거점’ 메뉴에서 추가하고, 배송 구역 안에 있어야 쓸 수 있습니다.</p>
      <div class="vehicles">
        {lockers.map((l) => (
          <PickCard on={used.includes(l.id)} onClick={() => toggle(l.id)} title={`${l.id} · ${l.name || l.id}`} warned={l.enabled === false}>
            <span class="muted small">{(l.compartments || []).map((c) => `${c.size} ${c.count}칸`).join(' · ')}</span>
            {l.enabled === false && <span class="v-warn">사용 안 함으로 되어 있어 플랫폼이 쓰지 않습니다</span>}
          </PickCard>
        ))}
      </div>
      {!lockers.length && <p class="muted small">등록된 무인보관함이 없습니다.</p>}
      {issuesAt(f.issues, 'robotDelivery', 'lockers').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      {used.length > 0 && (
        <label class="field">
          <span>보관 시간(시간). 지나면 현장요원이 회수합니다</span>
          <Num integer min={1} max={168} value={doc.robotDelivery.lockerKeepHours ?? 24} onChange={(v) => up((d) => (d.robotDelivery.lockerKeepHours = v))} />
        </label>
      )}
    </>
  );
}

function RelayAreaStep({ f, onOpenRelay }) {
  const doc = f.doc;
  const picked = doc.relayDelivery.relayHubs || [];
  const ctx = context();
  const hubs = [...ctx.registry.relayHubs.values()];
  const trunks = [...ctx.registry.services.values()].filter((s) => s.serviceType === 'pbv-route');
  const trunksPicked = doc.relayDelivery.trunkRoutes || [];
  const toggle = (id) => edit((d) => (d.relayDelivery.relayHubs = picked.includes(id) ? picked.filter((h) => h !== id) : [...picked, id]), f.path);
  return (
    <>
      <p class="muted small">왼쪽 지도에서 ‘운행 구역 그리기’로 배송 구역을 그립니다. 픽업지와 수령지가 모두 이 안이어야 합니다.</p>
      <h3 class="sub">중계거점</h3>
      <p class="muted small">PBV와 배송로봇이 화물을 넘기는 곳입니다. 지도나 아래 목록에서 고르세요.</p>
      <div class="vehicles">
        {hubs.map((h) => (
          <PickCard on={picked.includes(h.id)} onClick={() => toggle(h.id)} title={`${h.id} · ${h.name || h.id}`} warned={h.enabled === false}>
            <span class="muted small">{(h.methods || []).map((m) => METHOD_LABEL[m]).filter(Boolean).join(', ')}</span>
            <span class="muted small">
              {[h.staffHours?.length && `현장요원 ${h.staffHours.join(', ')}`, h.lockers?.length && `무인보관함 ${h.lockers.length}곳`, h.maxParcelSize && `화물 크기 ${h.maxParcelSize}까지`].filter(Boolean).join(' · ')}
            </span>
            {h.enabled === false && <span class="v-warn">임시 폐쇄 중이라 플랫폼이 쓰지 않습니다</span>}
          </PickCard>
        ))}
      </div>
      {!hubs.length && <p class="warn-box">등록된 중계거점이 없습니다. 먼저 지도에서 추가하세요.</p>}
      <button onClick={onOpenRelay}>중계거점 추가·고치기</button>
      {issuesAt(f.issues, 'relayDelivery', 'relayHubs').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      <h3 class="sub">노선 운행편으로 나르기</h3>
      <p class="muted small">
        거점 사이를 다니는 PBV 노선이 있으면, 그 운행편에도 화물을 싣습니다. 배정한 PBV보다 빨리 전달할 수 있을 때 씁니다. 운행편은 시각표대로 떠나고 화물을 기다리지 않습니다. 고르지 않으면 배정한 PBV만 씁니다.
      </p>
      <div class="vehicles">
        {trunks.map((s) => {
          const id = s.metadata.id;
          const on = trunksPicked.includes(id);
          const gap = trunkGap(id, picked.map((h) => ctx.registry.relayHubs.get(h)).filter(Boolean), ctx.registry);
          return (
            <PickCard on={on} onClick={() => edit((d) => setOrDelete(d.relayDelivery, 'trunkRoutes', on ? trunksPicked.filter((t) => t !== id) : [...trunksPicked, id]), f.path)} title={s.metadata.title || id} warned={!!gap}>
              <span class="muted small">{s.pbvRoute.robotBoarding ? '화물, 배송로봇 한 대' : '화물'}</span>
              {gap && <span class="v-warn">고른 중계거점 두 곳에 서지 않습니다. 중계거점의 ‘겹치는 노선 정류장’을 정하세요</span>}
            </PickCard>
          );
        })}
      </div>
      {!trunks.length && <p class="muted small">등록된 PBV 노선 서비스가 없습니다.</p>}
      {issuesAt(f.issues, 'relayDelivery', 'trunkRoutes').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
    </>
  );
}

function PbvVehicleRules({ f, onOpenSite, placing, setPlacing }) {
  const doc = f.doc;
  const up = (fn) => edit(fn, f.path);
  const set = (k, v) => up((d) => setOrDelete(d.pbvRoute, k, v));
  const rf = routeFileOf(doc.pbvRoute.route);
  return (
    <>
      <div class="grid">
        <Field label="최소 승객 정원" hint="이보다 정원이 작은 차량은 배정할 때 알려 줍니다">
          <Num integer min={1} allowEmpty value={doc.pbvRoute.minPassengerCapacity} onChange={(v) => set('minPassengerCapacity', v)} />
        </Field>
        <Field label="출발 전 최소 배터리(%)">
          <Num integer min={0} max={100} allowEmpty value={doc.pbvRoute.minBatteryPct} onChange={(v) => set('minBatteryPct', v)} />
        </Field>
        <Field label="정류장 기본 정차(초)" hint={rf ? '노선에 저장됩니다 (이 노선을 쓰는 모든 서비스에 적용)' : '노선을 먼저 고르세요'}>
          <Num integer min={0} allowEmpty value={rf?.doc.defaultDwellSec} onChange={(v) => rf && edit((d) => setOrDelete(d, 'defaultDwellSec', v), rf.path)} />
        </Field>
      </div>
      <label class="check">
        <input type="checkbox" checked={!!doc.pbvRoute.robotBoarding} onChange={(e) => set('robotBoarding', e.target.checked || undefined)} /> 연계 배송의 배송로봇을 운행편마다 한 대 태울 수 있음 (승객과 나뉜 구획이 있는 차량, 75초 넘게 서는 정류장에서만)
      </label>
      <DepotPick f={f} onOpenSite={onOpenSite} route={rf?.doc} agentIds={assignedAgents(doc.metadata?.id, doc.serviceType)} placing={placing} setPlacing={setPlacing} />
    </>
  );
}

function DrtRules({ f }) {
  const drt = f.doc.drt;
  const set = (k, v) => edit((d) => setOrDelete(d.drt, k, v), f.path);
  return (
    <>
      <p class="muted small">합승하지 않으므로 한 번에 한 팀만 태우고, 우회 없이 목적지로 바로 갑니다.</p>
      <div class="grid">
        <Field label="최대 대기(분)" hint="호출 후 탑승까지">
          <Num integer min={1} value={drt.maxWaitMin} onChange={(v) => set('maxWaitMin', v)} />
        </Field>
        <Field label="요청당 최대 인원" hint="배정 차량 정원보다 클 수 없습니다" issues={issuesAt(f.issues, 'drt', 'maxPartySize')}>
          <Num integer min={1} allowEmpty value={drt.maxPartySize} onChange={(v) => set('maxPartySize', v)} />
        </Field>
        <Field label="미탑승 대기(분)" hint="승객이 나오지 않으면 이만큼 기다렸다가 떠납니다. 비우면 5분">
          <Num integer min={1} max={30} allowEmpty value={drt.boardingWaitMin} onChange={(v) => set('boardingWaitMin', v)} />
        </Field>
        <Field label="사전 예약(분)" hint="0이면 즉시 호출만">
          <Num integer min={0} allowEmpty value={drt.advanceBookingMin} onChange={(v) => set('advanceBookingMin', v)} />
        </Field>
      </div>
    </>
  );
}

const METHOD_DESC = {
  staffManual: '두 거점의 현장요원이 로봇과 PBV 사이에서 화물을 옮겨 싣습니다.',
  lockerVia: '로봇이 무인보관함에 넣으면 현장요원이 꺼내 PBV에 싣습니다. 도착 거점은 현장요원이 옮깁니다.',
  robotBoarding: '로봇이 화물을 실은 채 PBV에 타고 도착 거점에서 내립니다.',
};

function RelayRules({ f }) {
  const picked = (f.doc.relayDelivery.transferMethods || []).filter((m) => METHOD_LABEL[m]); // 예전 파일의 직접 환적은 고칠 때 빠진다
  const reg = context().registry.relayHubs;
  const hubs = (f.doc.relayDelivery.relayHubs || []).map((h) => reg.get(h)).filter(Boolean);
  const order = Object.keys(METHOD_LABEL);
  const toggle = (m) => edit((d) => (d.relayDelivery.transferMethods = picked.includes(m) ? picked.filter((x) => x !== m) : order.filter((x) => x === m || picked.includes(x))), f.path);
  return (
    <>
      <h3 class="sub">환적 방식</h3>
      <p class="muted small">이 서비스에서 허용할 방식을 모두 고릅니다. 요청이 방식을 정하지 않으면 플랫폼이 가장 빨리 전달할 방식을 고릅니다.</p>
      <div class="vehicles">
        {order.map((m) => {
          const fits = methodFits(m, hubs);
          return (
            <PickCard on={picked.includes(m)} onClick={() => toggle(m)} title={METHOD_LABEL[m]} warned={!fits}>
              <span class="muted small">{METHOD_DESC[m]}</span>
              {fits ? <span class="ok-text small">✓ 고른 중계거점에서 쓸 수 있음</span> : <span class="v-warn">고른 중계거점으로는 모자람: {methodHubText(m)} 필요</span>}
            </PickCard>
          );
        })}
      </div>
      {issuesAt(f.issues, 'relayDelivery', 'transferMethods').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      <h3 class="sub">배송 조건·인증</h3>
      <CargoRules f={f} block="relayDelivery" />
    </>
  );
}

const PRIORITY = { 1: '긴급', 5: '보통', 9: '낮음' };
const priorityText = (p) => PRIORITY[p ?? 5] ?? `${p}등급`;
// 파일에 다른 등급이 적혀 있으면 그것도 보여 준다
const priorityOptions = (p) => [...new Set([1, 5, 9, p ?? 5])].sort((a, b) => a - b).map((x) => [x, priorityText(x)]);

// 화물 조건과 수령인 인증 (배송 서비스가 함께 쓴다). block: robotDelivery | pbvDelivery | relayDelivery
function CargoRules({ f, block }) {
  const rd = f.doc[block];
  const up = (fn) => edit(fn, f.path);
  const set = (k, v) => up((d) => setOrDelete(d[block], k, v));
  return (
    <div class="grid">
      <Field label="수령인 인증" hint="무인증 수령은 허용하지 않습니다" issues={issuesAt(f.issues, block, 'handoverMethods')}>
        <Chips
          value={rd.handoverMethods || []}
          options={[
            ['pin', 'PIN'],
            ['qr', 'QR'],
          ]}
          onChange={(v) => up((d) => (d[block].handoverMethods = v))}
        />
      </Field>
      <Field label="부재 시 대기(분)" hint={block === 'relayDelivery' ? '지나면 로봇 거점에 보관' : '지나면 픽업지로 반송'}>
        <Num integer min={1} allowEmpty value={rd.handoverWaitMin} onChange={(v) => set('handoverWaitMin', v)} />
      </Field>
      <Field label="우선순위" hint="차량이 모자라면 높은 요청부터 받습니다. 5분 기다릴 때마다 한 등급씩 올라갑니다" issues={issuesAt(f.issues, block, 'priority')}>
        <Select value={rd.priority ?? 5} options={priorityOptions(rd.priority)} onChange={(v) => set('priority', Number(v) === 5 ? undefined : Number(v))} />
      </Field>
      <Field label="최대 무게(kg)">
        <Num min={0.1} value={rd.maxWeightKg} onChange={(v) => set('maxWeightKg', v)} />
      </Field>
      <Field label="화물 크기" issues={issuesAt(f.issues, block, 'sizes')}>
        <Chips value={rd.sizes || []} options={['S', 'M', 'L']} onChange={(v) => up((d) => (d[block].sizes = v))} />
      </Field>
      <Field label="온도" wide>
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
    </div>
  );
}

// 차량 할당: 할당 파일에서 이 서비스 항목을 고친다. 차량마다 ODD·정원·다른 배정과 겹침을 바로 보여 준다
function VehicleStep({ f }) {
  const doc = f.doc;
  const info = TYPE_INFO[doc.serviceType];
  const kind = KIND_OF_SERVICE_TYPE[doc.serviceType];
  const id = doc.metadata?.id;
  const ctx = context();
  const files = state.files.filter((x) => x.doc?.kind === 'Assignment');
  const [pick, setPick] = useState(null);
  const target = files.find((x) => x.path === pick) || files.find((x) => (x.doc.entries || []).some((e) => e.service?.ref === id)) || files[0];
  const agents = [...ctx.registry.agents.values()].filter((a) => a.type in SERVICE_NEEDS[kind]);

  if (!agents.length) return <p class="err">등록된 {info.agentWord}이 없습니다. ‘차량·로봇’ 메뉴에서 먼저 등록하세요.</p>;
  if (!target) {
    return (
      <div>
        <p>할당 파일이 없습니다. 기간(예: 한 달)을 정한 할당 파일을 만들고 배정합니다.</p>
        <button
          class="accent"
          onClick={() => {
            const keep = state.active;
            addDoc(newAssignment(new Set(state.files.map((x) => x.doc?.metadata?.id).filter(Boolean))), '# 할당 (서비스 에디터에서 만듦)');
            state.active = keep;
          }}
        >
          할당 파일 만들기
        </button>
      </div>
    );
  }
  const up = (fn) => edit(fn, target.path);
  const mine = (target.doc.entries || []).map((e, i) => [e, i]).filter(([e]) => e.service?.kind === kind && e.service?.ref === id);
  const addEntry = () => {
    const hours = doc.hours || [];
    const days = DAYS.filter((d) => hours.some((h) => h.days.includes(d)));
    const from = hours.length ? fmt(Math.min(...hours.map((h) => minutes(h.from)))) : '09:00';
    const to = hours.length ? fmt(Math.max(...hours.map((h) => minutes(h.to)))) : '18:00';
    // PBV 노선 서비스는 막차가 노선을 다 돌 때까지 차량이 필요하므로 끝 시각을 한 시간 늘려 둔다
    const end = doc.serviceType === 'pbv-route' ? fmt(Math.min(minutes(to) + 60, 24 * 60)) : to;
    up((d) => (d.entries ||= []).push({ service: { kind, ref: id }, agents: [], ...(days.length && days.length < 7 ? { days } : {}), from, to: end }));
  };
  return (
    <div>
      <p class="muted small">
        기간·요일·시간대별로 이 서비스에 쓸 {info.agentWord}을 고릅니다. 그 안에서 어느 {info.agentWord}을 보낼지는 플랫폼이 실시간으로 정합니다.
      </p>
      {doc.serviceType === 'pbv-route' && <CrewNote doc={doc} dayText={dayText} />}
      <Field label="할당 파일 (기간)">
        <Select value={target.path} options={files.map((x) => [x.path, `${x.doc.metadata?.title || x.doc.metadata?.id} · ${x.doc.validFrom}~${x.doc.validTo}`])} onChange={setPick} />
      </Field>
      {mine.map(([e, i]) => (
        <EntryCard f={f} target={target} e={e} i={i} agents={agents} />
      ))}
      {!mine.length && <p class="warn-box">아직 이 서비스에 배정한 {info.agentWord}이 없습니다.</p>}
      {mine.length > 0 && doc.serviceType === 'relay-delivery' && <RelayCrewHint f={f} />}
      <button class={mine.length ? '' : 'accent'} onClick={addEntry}>
        + 시간대별 배정 추가
      </button>
    </div>
  );
}

// 연계 배송: 허용한 환적 방식마다 배정한 차량 중에 그 일을 할 수 있는 PBV와 로봇이 있는지
function RelayCrewHint({ f }) {
  const agents = assignedAgents(f.doc.metadata?.id, f.doc.serviceType).map((id) => context().registry.agents.get(id)).filter(Boolean);
  const none = Object.keys(TYPE_WORD).filter((t) => !agents.some((a) => a.type === t));
  if (none.length) return <p class="warn-box">연계 배송에는 PBV와 배송로봇이 모두 필요합니다. 아직 배정하지 않음: {none.map((t) => TYPE_WORD[t]).join(', ')}</p>;
  const gaps = (f.doc.relayDelivery.transferMethods || []).filter((m) => METHOD_NEEDS[m]).flatMap((m) =>
    Object.entries(METHOD_NEEDS[m])
      .filter(([t, caps]) => !agents.some((a) => a.type === t && !lacks(a, caps).length))
      .map(([t, caps]) => `${METHOD_LABEL[m]}: 맡을 수 있는 ${TYPE_WORD[t]} 없음 (필요한 능력 ${caps.join(', ')})`),
  );
  if (!gaps.length) return <p class="ok-text small">✓ 허용한 환적 방식마다 맡을 수 있는 PBV와 배송로봇이 있습니다.</p>;
  return (
    <div class="warn-box">
      <b>지금 배정으로는 할 수 없는 환적 방식이 있습니다</b>
      {gaps.map((g) => (
        <div class="small">{g}</div>
      ))}
    </div>
  );
}

function EntryCard({ f, target, e, i, agents }) {
  const doc = f.doc;
  const up = (fn) => edit(fn, target.path);
  const issues = issuesAt(target.issues, 'entries', i);
  const allDay = !e.from;
  const everyDay = !e.days;
  const warnsOf = (a) => {
    const w = oddGaps(a, doc).map((g) => `ODD 불일치: ${g}`);
    if (doc.serviceType === 'pbv-route' && doc.pbvRoute.minPassengerCapacity && a.passengerCapacity < doc.pbvRoute.minPassengerCapacity) w.push(`정원 ${a.passengerCapacity}명 < 최소 ${doc.pbvRoute.minPassengerCapacity}명`);
    if (doc.serviceType === 'drt' && doc.drt.maxPartySize && (a.passengerCapacity || 0) < doc.drt.maxPartySize) w.push(`정원 ${a.passengerCapacity}명 < 요청당 최대 인원 ${doc.drt.maxPartySize}명`);
    const need = lacks(a, SERVICE_NEEDS[KIND_OF_SERVICE_TYPE[doc.serviceType]][a.type]);
    if (doc.serviceType === 'pbv-delivery' && !a.cargo) w.push('화물 적재 정보 없음 (차량 화면에서 최대 적재와 크기를 넣으세요)');
    if (need.length) w.push(`필요한 능력 없음: ${need.join(', ')}`);
    else if (doc.serviceType === 'relay-delivery' && lacks(a, ['cargo.carry']).length && lacks(a, ['robot.carry']).length) w.push('화물도 로봇도 실을 수 없음');
    const mineSlots = slots(e);
    for (const x of state.files) {
      if (x.doc?.kind !== 'Assignment') continue;
      (x.doc.entries || []).forEach((o, j) => {
        if ((x === target && j === i) || !(o.agents || []).includes(a.id)) return;
        const hit = slots(o).find(([d, s, t]) => mineSlots.some(([d2, s2, t2]) => d === d2 && s < t2 && s2 < t));
        if (hit) {
          const svc = context().registry.services.get(o.service?.ref);
          w.push(`다른 배정과 겹침: ${svc?.metadata?.title || o.service?.ref} ${o.from || '00:00'}~${o.to || '24:00'}`);
        }
      });
    }
    return w;
  };
  return (
    <div class={`entry-card${issues.length ? ' bad' : ''}`}>
      <div class="entry-head">
        <b>배정 {i + 1}</b>
        <span class="muted small">
          {dayText(e.days)} {e.from ? `${e.from}~${e.to}` : '종일'}
        </span>
        <span class="grow" />
        <button class="icon danger" aria-label="이 배정 삭제" onClick={() => up((d) => d.entries.splice(i, 1))}>
          ✕
        </button>
      </div>
      <div class="entry-when">
        <label class="inline">
          <input type="checkbox" checked={everyDay} onChange={(ev) => up((d) => (ev.currentTarget.checked ? delete d.entries[i].days : (d.entries[i].days = [...DAYS])))} /> 매일
        </label>
        {!everyDay && <Chips value={e.days} options={DAY_OPTS} onChange={(v) => up((d) => setOrDelete(d.entries[i], 'days', v))} />}
        <label class="inline">
          <input
            type="checkbox"
            checked={allDay}
            onChange={(ev) =>
              up((d) => {
                if (ev.currentTarget.checked) {
                  delete d.entries[i].from;
                  delete d.entries[i].to;
                } else Object.assign(d.entries[i], { from: '09:00', to: '18:00' });
              })
            }
          />{' '}
          종일
        </label>
        {!allDay && (
          <span class="inline">
            <Time value={e.from} onChange={(v) => up((d) => (d.entries[i].from = v))} /> ~ <Time value={e.to} onChange={(v) => up((d) => (d.entries[i].to = v))} />
          </span>
        )}
      </div>
      {(() => {
        const ok = agents.filter((a) => !warnsOf(a).length);
        const missing = ok.filter((a) => !(e.agents || []).includes(a.id));
        return (
          <div class="btn-row">
            <span class="small">
              서비스 ODD·조건에 맞는 {TYPE_INFO[doc.serviceType].agentWord} <b>{ok.length}</b>대 / 전체 {agents.length}대
            </span>
            {missing.length > 0 && (
              <button class="small accent" onClick={() => up((d) => (d.entries[i].agents = [...new Set([...(d.entries[i].agents || []), ...missing.map((a) => a.id)])]))}>
                맞는 {missing.length}대 모두 고르기
              </button>
            )}
          </div>
        );
      })()}
      <div class="vehicles">
        {[...agents].sort((a, b) => (warnsOf(a).length ? 1 : 0) - (warnsOf(b).length ? 1 : 0)).map((a) => {
          const on = (e.agents || []).includes(a.id);
          const warns = warnsOf(a);
          return (
            <button class={`vehicle${on ? ' on' : ''}${warns.length ? ' warned' : ''}`} aria-pressed={on} onClick={() => up((d) => (d.entries[i].agents = on ? d.entries[i].agents.filter((x) => x !== a.id) : [...d.entries[i].agents, a.id]))}>
              <span class="check" aria-hidden="true">
                {on ? '✓' : ''}
              </span>
              <span class="v-main">
                <b>
                  {a.id} · {a.name}
                </b>
                <span class="muted small">
                  {a.type === 'pbv' && ['pbv-route', 'drt'].includes(doc.serviceType) ? `정원 ${a.passengerCapacity}명` : a.cargo ? `${a.cargo.maxWeightKg}kg ${(a.cargo.sizes || []).join('/')}${doc.serviceType === 'pbv-delivery' ? ` · 구획 ${a.cargo.compartments ?? 1}개` : ''}` : '화물 적재 정보 없음'}
                  {` · ${oddText(a.odd)}`}
                </span>
                {warns.length ? warns.map((w) => <span class="v-warn">{w}</span>) : <span class="ok-text small">✓ 서비스 ODD·조건에 맞음</span>}
              </span>
            </button>
          );
        })}
      </div>
      {issues.map((x) => (
        <div class="err">{x.msg}</div>
      ))}
    </div>
  );
}

function ReviewStep({ f, onShowFile }) {
  const doc = f.doc;
  const info = TYPE_INFO[doc.serviceType];
  const ctx = context();
  const up = (fn) => edit(fn, f.path);
  const [adv, setAdv] = useState(false);
  const block = BLOCK[doc.serviceType];
  const st = serviceStatus(f);
  const odd = doc.odd;
  const rows = [['유형', info.long], ['운영 시간', hoursText(doc.hours) || '없음']];
  if (doc.serviceType === 'pbv-route') {
    const r = ctx.registry.routes.get(doc.pbvRoute.route);
    rows.push(['노선', r ? `${r.metadata.title} (정류장 ${(r.stops || []).length}개)` : '없음'], ['배차 간격', `${doc.pbvRoute.headwayMin}분`], ['최소 정원·배터리', `${doc.pbvRoute.minPassengerCapacity ?? '-'}명 · ${doc.pbvRoute.minBatteryPct ?? '-'}%`], ['차고지', ctx.registry.sites.get(doc.pbvRoute.depot)?.name || doc.pbvRoute.depot || `차량마다 자기 소속 차고지${st.agents.length ? ` (${homesText(st.agents)})` : ''}`]);
  } else if (doc.serviceType === 'drt') {
    const d = doc.drt;
    rows.push(['운행 구역', `꼭짓점 ${(doc.area || []).length}개 · 정차 금지 구역 ${(d.noStopZones || []).length}곳`], ['승하차', '걸어갈 수 있는 승차점에서 하차점까지 (합승 없음)'], ['호출 조건', `최대 대기 ${d.maxWaitMin}분 · 미탑승 대기 ${d.boardingWaitMin ?? 5}분 · 한 팀 최대 ${d.maxPartySize ?? '-'}명 · 사전 예약 ${d.advanceBookingMin ? `${d.advanceBookingMin}분 전까지` : '없음'}`]);
  } else if (doc.serviceType === 'relay-delivery') {
    const d = doc.relayDelivery;
    rows.push(['배송 구역', `꼭짓점 ${(doc.area || []).length}개`], ['중계거점', (d.relayHubs || []).map((h) => ctx.registry.relayHubs.get(h)?.name || h).join(', ') || '없음'], ['간선으로 쓰는 노선', (d.trunkRoutes || []).map((t) => ctx.registry.services.get(t)?.metadata?.title || t).join(', ') || '없음 (배정한 PBV)'], ['환적 방식', (d.transferMethods || []).map((m) => METHOD_LABEL[m]).join(', ') || '없음'], ['인증·부재 시 대기', `${(d.handoverMethods || []).map((m) => m.toUpperCase()).join('/')} · ${d.handoverWaitMin ?? '-'}분`], ['화물', `${d.maxWeightKg}kg · ${(d.sizes || []).join('/')}`], ['우선순위', priorityText(d.priority)]);
  } else if (doc.serviceType === 'pbv-delivery') {
    const d = doc.pbvDelivery;
    rows.push(['운행 구역', `꼭짓점 ${(doc.area || []).length}개 · 정차 금지 구역 ${(d.noStopZones || []).length}곳`], ['함께 싣기', '차량의 화물 구획 수만큼 (최대 4건)'], ['인증·부재 시 대기', `${(d.handoverMethods || []).map((m) => m.toUpperCase()).join('/')} · ${d.handoverWaitMin ?? '-'}분`], ['화물', `${d.maxWeightKg}kg · ${(d.sizes || []).join('/')}`], ['우선순위', priorityText(d.priority)]);
  } else {
    const d = doc.robotDelivery;
    rows.push(['배송 구역', `꼭짓점 ${(doc.area || []).length}개`], ['배송 거점', (d.hubs || []).map((h) => ctx.registry.sites.get(h)?.name || h).join(', ') || '없음'], ['가맹점', (d.stores || []).map((s) => s.name).join(', ') || '없음'], ['무인보관함', (d.lockers || []).map((l) => ctx.registry.lockers.get(l)?.name || l).join(', ') || '없음'], ['인증·부재 시 대기', `${(d.handoverMethods || []).map((m) => m.toUpperCase()).join('/')} · ${d.handoverWaitMin ?? '-'}분`], ['화물', `${d.maxWeightKg}kg · ${(d.sizes || []).join('/')}`], ['우선순위', priorityText(d.priority)]);
  }
  rows.push(['ODD', odd ? `${odd.zones.map((z) => ctx.registry.zones.get(z)?.name || z).join(', ')}${odd.timeOfDay ? ` · ${odd.timeOfDay.map((x) => TIME_LABEL[x]).join('·')}` : ''}${odd.weather ? ` · ${odd.weather.map((x) => WEATHER_LABEL[x]).join('·')}` : ''}` : '없음']);
  rows.push([info.agentWord, st.agents.join(', ') || '미할당']);
  const crew = crewOf(doc);
  if (crew) rows.push(['필요한 차량', `${crew.need}대${st.agents.length && crew.gaps.length ? ` · 배정이 ${shortBy(crew)}대 모자람` : ''}`]);
  const all = [...f.issues, ...assignmentIssues(doc)];
  return (
    <div>
      <dl class="review">
        {rows.map(([k, v]) => (
          <>
            <dt>{k}</dt>
            <dd>{v}</dd>
          </>
        ))}
      </dl>
      {all.length ? (
        <div class="err-box">
          <b>저장 전에 확인할 점 {all.length}건</b>
          <ul>
            {all.map((x) => (
              <li>{x.msg}</li>
            ))}
          </ul>
        </div>
      ) : (
        <p class="ok-box">검증을 통과했습니다. 저장하면 플랫폼이 이 설정으로 운영합니다.</p>
      )}
      <button class="link adv-toggle" aria-expanded={adv} onClick={() => setAdv(!adv)}>
        고급 설정 ({DEFAULT_TEMPLATE[doc.serviceType] ? 'id, 템플릿, 파일' : 'id, 파일'}) {adv ? '▲' : '▼'}
      </button>
      {adv && (
        <div class="grid">
          <Field label="서비스 id" hint="할당 파일이 이 id로 가리킵니다" issues={issuesAt(f.issues, 'metadata', 'id')}>
            <Text
              mono
              value={doc.metadata?.id}
              onChange={(v) => {
                const old = doc.metadata.id;
                up((d) => (d.metadata.id = v));
                for (const x of state.files) if (x.doc?.kind === 'Assignment' && (x.doc.entries || []).some((e) => e.service?.ref === old)) edit((d) => d.entries.forEach((e) => e.service.ref === old && (e.service.ref = v)), x.path);
                for (const x of state.files) if (x.doc?.relayDelivery?.trunkRoutes?.includes(old)) edit((d) => (d.relayDelivery.trunkRoutes = d.relayDelivery.trunkRoutes.map((t) => (t === old ? v : t))), x.path);
              }}
            />
          </Field>
          {DEFAULT_TEMPLATE[doc.serviceType] && (
            <Field label="임무 템플릿" issues={issuesAt(f.issues, block, 'template')}>
              <Select value={doc[block].template || DEFAULT_TEMPLATE[doc.serviceType]} options={[...ctx.templateNames].sort()} onChange={(v) => up((d) => setOrDelete(d[block], 'template', v === DEFAULT_TEMPLATE[doc.serviceType] ? undefined : v))} />
            </Field>
          )}
          <Field label="설명" wide>
            <Text value={doc.metadata?.description} onChange={(v) => up((d) => setOrDelete(d.metadata, 'description', v))} />
          </Field>
          <Field label="파일" wide>
            <span class="btn-row">
              <span class="mono">{f.path}</span>
              <button class="small" onClick={() => onShowFile(f.path)}>
                YAML 보기
              </button>
            </span>
          </Field>
        </div>
      )}
    </div>
  );
}
