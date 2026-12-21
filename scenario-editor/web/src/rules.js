// 차량 등록(Fleet), 서비스 설정(ServiceConfig), 할당(Assignment)의 의미 검증.
// tools/service_rules.py와 같은 규칙. 한쪽을 고치면 다른 쪽도 고치고 `npm test`로 판정을 비교한다.
export const DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
export const DAY_LABEL = { mon: '월', tue: '화', wed: '수', thu: '목', fri: '금', sat: '토', sun: '일' };
// 서비스 종류별로 차량이 갖춰야 할 능력
export const SERVICE_NEEDS = {
  pbvRoute: ['pbv', ['navigate.road', 'passenger.board', 'passenger.carry']],
  drt: ['pbv', ['navigate.road', 'passenger.board', 'passenger.carry']],
  robotDelivery: ['robot', ['navigate.sidewalk', 'cargo.carry']],
};
export const AGENT_NEEDS = { pbv: ['navigate.road'], robot: ['navigate.sidewalk'] };
export const SERVICE_TYPE_OF_KIND = { drt: 'drt', robotDelivery: 'robot-delivery' };

const e = (path, msg) => ({ path, msg });
export const minutes = (hhmm) => {
  const [h, m] = hhmm.split(':').map(Number);
  return h * 60 + m;
};

function dup(list, what, path) {
  const ids = (list || []).map((x) => x && x.id);
  const d = [...new Set(ids.filter((i, k) => ids.indexOf(i) !== k))].sort();
  return d.length ? [e(path, `${what} id 중복: ${d.join(', ')}`)] : [];
}

// 작업 공간의 문서들에서 거점·차량·서비스 목록을 모은다. docs: [{ doc }]
export function buildRegistry(docs) {
  const sites = new Map();
  const agents = new Map();
  const services = new Map();
  for (const { doc } of docs) {
    if (!doc || typeof doc !== 'object') continue;
    if (doc.kind === 'Fleet') {
      for (const s of doc.sites || []) if (s && s.id) sites.set(s.id, s);
      for (const a of doc.agents || []) if (a && a.id) agents.set(a.id, a);
    }
    if (doc.kind === 'ServiceConfig' && doc.metadata?.id) services.set(doc.metadata.id, doc);
  }
  return { sites, agents, services };
}

export function checkFleet(doc) {
  const sites = doc.sites || [];
  const agents = doc.agents || [];
  const errs = [...dup(sites, '거점', ['sites']), ...dup(agents, '차량', ['agents'])];
  const siteIds = new Set(sites.map((s) => s.id));
  agents.forEach((a, i) => {
    if (a.home && !siteIds.has(a.home)) errs.push(e(['agents', i, 'home'], `${a.id}.home: sites에 없는 거점 '${a.home}'`));
    const need = (AGENT_NEEDS[a.type] || []).filter((c) => !a.capabilities.includes(c));
    if (need.length) errs.push(e(['agents', i, 'capabilities'], `${a.id}: ${a.type} 차량에 필요한 능력 없음 ${need.join(', ')}`));
  });
  return errs;
}

// templateNames: Set(템플릿 이름)
export function checkService(doc, registry, templateNames) {
  const errs = [];
  (doc.hours || []).forEach((h, i) => {
    if (minutes(h.from) >= minutes(h.to)) errs.push(e(['hours', i], `운영 시간 ${i + 1}: 시작 ${h.from}이 끝 ${h.to}보다 늦거나 같음`));
  });
  if (doc.serviceType === 'drt') {
    const drt = doc.drt;
    const stops = drt.virtualStops || [];
    errs.push(...dup(stops, '가상 정류장', ['drt', 'virtualStops']));
    if (drt.pickupMode === 'virtualStops' && !stops.length) errs.push(e(['drt', 'virtualStops'], '가상 정류장 방식인데 정류장이 없음'));
    const tpl = drt.template || 'drt-trip';
    if (!templateNames.has(tpl)) errs.push(e(['drt', 'template'], `templates/에 없는 템플릿 '${tpl}'`));
  } else {
    const rd = doc.robotDelivery;
    for (const h of rd.hubs) {
      const site = registry.sites.get(h);
      if (!site) errs.push(e(['robotDelivery', 'hubs'], `차량 등록에 없는 거점 '${h}'`));
      else if (site.kind !== 'robotBase') errs.push(e(['robotDelivery', 'hubs'], `'${h}'는 로봇 거점(robotBase)이 아님`));
    }
    const tpl = rd.template || 'robot-parcel-delivery';
    if (!templateNames.has(tpl)) errs.push(e(['robotDelivery', 'template'], `templates/에 없는 템플릿 '${tpl}'`));
  }
  return errs;
}

// 할당 항목이 차지하는 [요일, 시작분, 끝분] 목록. 요일·시간이 없으면 매일 종일
export function slots(entry) {
  const days = entry.days || DAYS;
  const start = entry.from ? minutes(entry.from) : 0;
  const end = entry.to ? minutes(entry.to) : 24 * 60;
  return days.map((d) => [d, start, end]);
}

// routes: Set(노선 id)
export function checkAssignment(doc, registry, routes) {
  const errs = [];
  if (doc.validFrom > doc.validTo) errs.push(e(['validTo'], `validFrom(${doc.validFrom})이 validTo(${doc.validTo})보다 늦음`));
  const used = new Map(); // 차량 id → [[요일, 시작, 끝, 항목 번호]]
  doc.entries.forEach((en, i) => {
    const { kind, ref } = en.service;
    const where = ['entries', i];
    const n = `항목 ${i + 1}`;
    if (en.from && minutes(en.from) >= minutes(en.to)) {
      errs.push(e(where, `${n}: 시작 ${en.from}이 끝 ${en.to}보다 늦거나 같음`));
      return;
    }
    if (kind === 'pbvRoute') {
      if (!routes.has(ref)) errs.push(e([...where, 'service'], `${n}: routes/에 없는 노선 '${ref}'`));
    } else {
      const svc = registry.services.get(ref);
      const want = SERVICE_TYPE_OF_KIND[kind];
      if (!svc) errs.push(e([...where, 'service'], `${n}: services/에 없는 서비스 '${ref}'`));
      else if (svc.serviceType !== want) errs.push(e([...where, 'service'], `${n}: '${ref}'는 ${svc.serviceType} 서비스라 ${kind}에 쓸 수 없음`));
    }
    const [agentType, caps] = SERVICE_NEEDS[kind];
    for (const aid of en.agents) {
      const a = registry.agents.get(aid);
      if (!a) {
        errs.push(e([...where, 'agents'], `${n}: 차량 등록에 없는 차량 '${aid}'`));
        continue;
      }
      const missing = caps.filter((c) => !(a.capabilities || []).includes(c));
      if (a.type !== agentType) errs.push(e([...where, 'agents'], `${n}: ${aid}는 ${a.type}라 ${kind} 서비스에 쓸 수 없음`));
      else if (missing.length) errs.push(e([...where, 'agents'], `${n}: ${aid}에 필요한 능력 없음 ${missing.join(', ')}`));
      const mine = slots(en);
      const hit = mine.flatMap(([d, s, t]) => (used.get(aid) || []).filter(([d2, s2, t2]) => d === d2 && s < t2 && s2 < t).map((x) => [d, x[3]]))[0];
      if (hit) errs.push(e([...where, 'agents'], `${n}: ${aid}가 항목 ${hit[1] + 1}과 ${DAY_LABEL[hit[0]]}요일 시간대가 겹침`));
      used.set(aid, [...(used.get(aid) || []), ...mine.map(([d, s, t]) => [d, s, t, i])]);
    }
  });
  return errs;
}
