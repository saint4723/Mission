// ODD 구역(OddZoneSet), 차량 등록(Fleet), 서비스 설정(ServiceConfig), 할당(Assignment)의 의미 검증.
// tools/service_rules.py와 같은 규칙. 한쪽을 고치면 다른 쪽도 고치고 `npm test`로 판정을 비교한다.
export const DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
export const DAY_LABEL = { mon: '월', tue: '화', wed: '수', thu: '목', fri: '금', sat: '토', sun: '일' };
// 서비스 종류별로 쓸 수 있는 차량 종류와 그 차량이 갖춰야 할 능력
export const SERVICE_NEEDS = {
  pbvRoute: { pbv: ['navigate.road', 'passenger.board', 'passenger.carry'] },
  drt: { pbv: ['navigate.road', 'passenger.board', 'passenger.carry'] },
  robotDelivery: { robot: ['navigate.sidewalk', 'cargo.carry'] },
  pbvDelivery: { pbv: ['navigate.road', 'cargo.carry', 'cargo.lock', 'cargo.unload'] },
  relayDelivery: { pbv: ['navigate.road'], robot: ['navigate.sidewalk', 'cargo.carry'] },
};
export const AGENT_NEEDS = { pbv: ['navigate.road'], robot: ['navigate.sidewalk'] };
export const SERVICE_TYPE_OF_KIND = { pbvRoute: 'pbv-route', drt: 'drt', robotDelivery: 'robot-delivery', pbvDelivery: 'pbv-delivery', relayDelivery: 'relay-delivery' };
export const KIND_OF_SERVICE_TYPE = { 'pbv-route': 'pbvRoute', drt: 'drt', 'robot-delivery': 'robotDelivery', 'pbv-delivery': 'pbvDelivery', 'relay-delivery': 'relayDelivery' };
export const DEFAULT_TEMPLATE = { 'pbv-route': 'pbv-fixed-route', drt: 'drt-trip', 'robot-delivery': 'robot-parcel-delivery', 'pbv-delivery': 'pbv-parcel-delivery' };
export const BLOCK = { 'pbv-route': 'pbvRoute', drt: 'drt', 'robot-delivery': 'robotDelivery', 'pbv-delivery': 'pbvDelivery', 'relay-delivery': 'relayDelivery' };
// 환적 방식마다 필요한 거점: [방식, 그 방식을 쓸 수 있어야 하는 거점 수]. 보관함 경유는 도착지에서 현장요원이 꺼낸다
const METHOD_HUBS = {
  staffManual: [['staffManual', 2]],
  lockerVia: [['lockerVia', 1], ['staffManual', 1]],
  robotBoarding: [['robotBoarding', 2]],
};
export const METHOD_LABEL = { staffManual: '현장요원 수작업', lockerVia: '무인보관함 경유', robotBoarding: '로봇 탑승' };
export const TIME_LABEL = { day: '주간', night: '야간' };
export const WEATHER_LABEL = { clear: '맑음', rain: '비', snow: '눈', fog: '안개' };
export const ROAD_LABEL = { general: '일반 도로', busOnly: '버스 전용 도로', sidewalk: '보도', crosswalk: '횡단보도' };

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

// 여러 파일에 나누어 적어도 저장소 전체에서 하나뿐이어야 하는 id: 문서 종류 → [목록 이름, 부르는 말]
export const SHARED = {
  Fleet: [['sites', '거점'], ['agents', '차량']],
  OddZoneSet: [['zones', 'ODD 구역']],
  RelayHubSet: [['hubs', '중계거점']],
  LockerSet: [['lockers', '무인보관함']],
  InfraSet: [['units', '이동형 인프라']],
};

const yamlFirst = (f) => (f.path.startsWith('YAML/') ? 0 : 1);
// 플랫폼이 읽지 않는 중계거점·보관함·이동형 인프라 파일: 종류와 문서 id가 같은 파일이 앞에(YAML/ 먼저) 있다. 돌려주는 값: 읽지 않는 파일 → 대신 읽는 파일
export function unreadRelayFiles(files) {
  const first = new Map();
  const out = new Map();
  for (const f of [...files].sort((a, b) => yamlFirst(a) - yamlFirst(b) || (a.path < b.path ? -1 : 1))) {
    if (!['RelayHubSet', 'LockerSet', 'InfraSet'].includes(f.doc?.kind) || f.errors?.length) continue;
    const k = `${f.doc.kind}/${f.doc.metadata?.id}`;
    if (first.has(k)) out.set(f, first.get(k));
    else first.set(k, f);
  }
  return out;
}

// 다른 파일과 겹치는 id. files: [{ path, doc }]. 돌려주는 값: 경로 → [{ path, msg, shared: { key, id, other } }]
// 문서 id가 같은 파일은 플랫폼이 앞의 것(YAML/ 먼저)만 읽으므로 뒤의 것은 보지 않는다
export function sharedIds(files) {
  const seen = new Set();
  const where = new Map(); // 종류/목록/id → [{ file, i }]
  for (const f of [...files].sort((a, b) => yamlFirst(a) - yamlFirst(b) || (a.path < b.path ? -1 : 1))) {
    const lists = SHARED[f.doc?.kind];
    if (!lists) continue;
    const doc = `${f.doc.kind}/${f.doc.metadata?.id}`;
    if (seen.has(doc)) continue;
    seen.add(doc);
    for (const [key, word] of lists) {
      (Array.isArray(f.doc[key]) ? f.doc[key] : []).forEach((x, i) => {
        if (!x?.id) return;
        const k = `${key}/${x.id}`;
        if (!where.has(k)) where.set(k, []);
        where.get(k).push({ path: f.path, key, word, id: x.id, i });
      });
    }
  }
  const out = new Map();
  for (const hits of where.values()) {
    for (const h of hits) {
      const other = hits.find((o) => o.path !== h.path);
      if (!other) continue;
      if (!out.has(h.path)) out.set(h.path, []);
      out.get(h.path).push({ ...e([h.key, h.i, 'id'], `${h.word} id 중복: ${h.id} (${other.path}에도 있음)`), shared: { key: h.key, id: h.id, other: other.path } });
    }
  }
  return out;
}

// 작업 공간의 문서들에서 ODD 구역·노선·거점·차량·서비스 목록을 모은다. docs: [{ doc }]
export function buildRegistry(docs) {
  const zones = new Map();
  const routes = new Map();
  const sites = new Map();
  const agents = new Map();
  const services = new Map();
  const relayHubs = new Map();
  const lockers = new Map();
  for (const { doc } of docs) {
    if (!doc || typeof doc !== 'object') continue;
    if (doc.kind === 'Fleet') {
      for (const s of doc.sites || []) if (s && s.id) sites.set(s.id, s);
      for (const a of doc.agents || []) if (a && a.id) agents.set(a.id, a);
    }
    if (doc.kind === 'ServiceConfig' && doc.metadata?.id) services.set(doc.metadata.id, doc);
    if (doc.kind === 'RelayHubSet') for (const h of doc.hubs || []) if (h && h.id) relayHubs.set(h.id, h);
    if (doc.kind === 'LockerSet') for (const l of doc.lockers || []) if (l && l.id) lockers.set(l.id, l);
    if (doc.kind === 'OddZoneSet') for (const z of doc.zones || []) if (z && z.id) zones.set(z.id, z);
    if (doc.kind === 'Route' && doc.metadata?.id) routes.set(doc.metadata.id, doc);
  }
  return { sites, agents, services, zones, routes, relayHubs, lockers };
}

const zoneRefs = (odd, registry, path) => ((odd && odd.zones) || []).filter((z) => !registry.zones.has(z)).map((z) => e(path, `odd/에 없는 ODD 구역 '${z}'`));

// 차량 ODD가 서비스 ODD를 덮지 못하는 점들. 차량이 시간대·날씨를 적지 않았으면 제한 없음으로 본다.
// 연계 배송은 도로와 보도를 나눠 맡으므로 서비스 구역 가운데 하나만 다녀도 된다
export function oddGaps(agent, svc) {
  if (!svc || svc.serviceType !== 'relay-delivery' || !svc.odd || !agent.odd) return allGaps(agent, svc);
  const shared = svc.odd.zones.filter((z) => agent.odd.zones.includes(z));
  if (!shared.length) return [`구역 ${svc.odd.zones.join(', ')} 중 다닐 수 있는 곳이 없음`];
  return allGaps(agent, { odd: { ...svc.odd, zones: shared } });
}

function allGaps(agent, svc) {
  const need = svc && svc.odd;
  if (!need) return [];
  const have = agent.odd;
  if (!have) return ['차량 ODD가 없음'];
  const gaps = [];
  const zones = need.zones.filter((z) => !have.zones.includes(z));
  if (zones.length) gaps.push(`구역 ${zones.join(', ')} 운행 불가`);
  for (const [key, label] of [
    ['timeOfDay', TIME_LABEL],
    ['weather', WEATHER_LABEL],
  ]) {
    if (!(key in have)) continue;
    const miss = (need[key] || []).filter((v) => !have[key].includes(v)).map((v) => label[v]);
    if (miss.length) gaps.push(`${miss.join(', ')} 운행 불가`);
  }
  return gaps;
}

export function checkOdd(doc) {
  return dup(doc.zones, 'ODD 구역', ['zones']);
}

export function checkFleet(doc, registry) {
  const sites = doc.sites || [];
  const agents = doc.agents || [];
  const errs = [...dup(sites, '거점', ['sites']), ...dup(agents, '차량', ['agents'])];
  const siteIds = new Set(sites.map((s) => s.id));
  agents.forEach((a, i) => {
    if (a.home && !siteIds.has(a.home) && !registry.sites.has(a.home)) errs.push(e(['agents', i, 'home'], `${a.id}.home: 등록되지 않은 거점 '${a.home}'`));
    const need = (AGENT_NEEDS[a.type] || []).filter((c) => !a.capabilities.includes(c));
    if (need.length) errs.push(e(['agents', i, 'capabilities'], `${a.id}: ${a.type} 차량에 필요한 능력 없음 ${need.join(', ')}`));
    errs.push(...zoneRefs(a.odd, registry, ['agents', i, 'odd']).map((x) => ({ ...x, msg: `${a.id}: ${x.msg}` })));
  });
  return errs;
}

// templateNames: Set(템플릿 이름)
export function checkService(doc, registry, templateNames) {
  const errs = [];
  (doc.hours || []).forEach((h, i) => {
    if (minutes(h.from) >= minutes(h.to)) errs.push(e(['hours', i], `운영 시간 ${i + 1}: 시작 ${h.from}이 끝 ${h.to}보다 늦거나 같음`));
  });
  errs.push(...zoneRefs(doc.odd, registry, ['odd']));
  const st = doc.serviceType;
  const block = doc[BLOCK[st]];
  if (st === 'pbv-route') {
    const route = registry.routes.get(block.route);
    if (!route) errs.push(e(['pbvRoute', 'route'], `routes/에 없는 노선 '${block.route}'`));
    else if (doc.odd && !doc.odd.zones.includes(route.odd)) errs.push(e(['odd'], `노선의 ODD 구역 '${route.odd}'이 없음`));
    if ('depot' in block) {
      const site = registry.sites.get(block.depot);
      if (!site) errs.push(e(['pbvRoute', 'depot'], `차량 등록에 없는 차고지 '${block.depot}'`));
      else if (site.kind !== 'depot') errs.push(e(['pbvRoute', 'depot'], `'${block.depot}'는 차고지(depot)가 아님`));
    }
  } else if (st === 'drt') {
    errs.push(...dup(block.noStopZones, '정차 금지 구역', ['drt', 'noStopZones']));
    const party = block.maxPartySize;
    const caps = [...registry.agents.values()].filter((a) => a.type === 'pbv').map((a) => a.passengerCapacity || 0);
    if (party && caps.length && party > Math.max(...caps)) errs.push(e(['drt', 'maxPartySize'], `요청당 최대 인원 ${party}명을 태울 수 있는 등록 차량이 없음 (최대 정원 ${Math.max(...caps)}명)`));
  } else if (st === 'pbv-delivery') {
    errs.push(...dup(block.noStopZones, '정차 금지 구역', ['pbvDelivery', 'noStopZones']));
  } else if (st === 'relay-delivery') {
    return [...errs, ...checkRelay(block, registry)];
  } else {
    for (const h of block.hubs) {
      const site = registry.sites.get(h);
      if (!site) errs.push(e(['robotDelivery', 'hubs'], `차량 등록에 없는 거점 '${h}'`));
      else if (site.kind !== 'robotBase') errs.push(e(['robotDelivery', 'hubs'], `'${h}'는 로봇 거점(robotBase)이 아님`));
    }
    errs.push(...dup(block.stores, '가맹점', ['robotDelivery', 'stores']));
    for (const l of block.lockers || []) if (!registry.lockers.has(l)) errs.push(e(['robotDelivery', 'lockers'], `무인보관함 목록에 없는 보관함 '${l}'`));
  }
  const tpl = block.template || DEFAULT_TEMPLATE[st];
  if (!templateNames.has(tpl)) errs.push(e([BLOCK[st], 'template'], `templates/에 없는 템플릿 '${tpl}'`));
  return errs;
}

function checkRelay(block, registry) {
  const missing = block.relayHubs.filter((h) => !registry.relayHubs.has(h));
  if (missing.length) return missing.map((h) => e(['relayDelivery', 'relayHubs'], `relay-hubs/에 없는 중계거점 '${h}'`));
  const hubs = block.relayHubs.map((h) => registry.relayHubs.get(h));
  const methods = block.transferMethods.filter((m) => METHOD_HUBS[m]); // 직접 환적(direct)은 더 쓰지 않는다
  return [
    ...(methods.length ? [] : [e(['relayDelivery', 'transferMethods'], '쓸 수 있는 환적 방식이 없음 (직접 환적은 더 쓰지 않음)')]),
    ...methods.filter((m) => !methodFits(m, hubs)).map((m) => e(['relayDelivery', 'transferMethods'], `${METHOD_LABEL[m]}에 필요한 중계거점이 모자람 (서로 다른 ${methodHubText(m)})`)),
    ...(block.trunkRoutes || []).map((t) => trunkGap(t, hubs, registry)).filter(Boolean).map((msg) => e(['relayDelivery', 'trunkRoutes'], msg)),
  ];
}

// 이 노선 서비스를 고른 중계거점(hubs) 사이의 간선으로 쓸 수 없는 까닭. 쓸 수 있으면 null
export function trunkGap(id, hubs, registry) {
  const svc = registry.services.get(id);
  if (!svc || svc.serviceType !== 'pbv-route') return `간선으로 쓸 노선 서비스가 없음 '${id}'`;
  const route = registry.routes.get(svc.pbvRoute?.route);
  if (!route) return null; // 노선이 없는 것은 그 서비스에서 알려 준다
  const stops = new Set([...(route.stops || []), ...(route.returnStops || [])].map((s) => s.id));
  return new Set(hubs.map((h) => h.stop).filter((s) => stops.has(s))).size < 2 ? `'${id}'의 노선이 서비스의 중계거점 두 곳에 서지 않음 (중계거점의 정류장을 확인)` : null;
}

// 고른 중계거점(hubs)으로 이 환적 방식을 쓸 수 있는가
export function methodFits(m, hubs) {
  return hubs.length >= METHOD_HUBS[m].reduce((s, [, n]) => s + n, 0) && METHOD_HUBS[m].every(([need, n]) => hubs.filter((h) => h.methods.includes(need)).length >= n);
}
export const methodHubText = (m) => METHOD_HUBS[m].map(([need, n]) => `${METHOD_LABEL[need]} 거점 ${n}곳`).join(', ');

// 할당 항목이 차지하는 [요일, 시작분, 끝분] 목록. 요일·시간이 없으면 매일 종일
export function slots(entry) {
  const days = entry.days || DAYS;
  const start = entry.from ? minutes(entry.from) : 0;
  const end = entry.to ? minutes(entry.to) : 24 * 60;
  return days.map((d) => [d, start, end]);
}

export function checkAssignment(doc, registry) {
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
    let svc = registry.services.get(ref);
    const want = SERVICE_TYPE_OF_KIND[kind];
    if (!svc) errs.push(e([...where, 'service'], `${n}: services/에 없는 서비스 '${ref}'`));
    else if (svc.serviceType !== want) {
      errs.push(e([...where, 'service'], `${n}: '${ref}'는 ${svc.serviceType} 서비스라 ${kind}에 쓸 수 없음`));
      svc = null;
    }
    const needs = SERVICE_NEEDS[kind];
    for (const aid of en.agents) {
      const a = registry.agents.get(aid);
      if (!a) {
        errs.push(e([...where, 'agents'], `${n}: 차량 등록에 없는 차량 '${aid}'`));
        continue;
      }
      const fits = a.type in needs;
      const missing = (needs[a.type] || []).filter((c) => !(a.capabilities || []).includes(c));
      if (!fits) errs.push(e([...where, 'agents'], `${n}: ${aid}는 ${a.type}라 ${kind} 서비스에 쓸 수 없음`));
      else if (missing.length) errs.push(e([...where, 'agents'], `${n}: ${aid}에 필요한 능력 없음 ${missing.join(', ')}`));
      else if (kind === 'relayDelivery' && !a.capabilities.some((c) => c === 'cargo.carry' || c === 'robot.carry')) errs.push(e([...where, 'agents'], `${n}: ${aid}는 화물(cargo.carry)도 로봇(robot.carry)도 실을 수 없음`));
      if (svc && fits && kind === 'drt' && svc.drt.maxPartySize && (a.passengerCapacity || 0) < svc.drt.maxPartySize) errs.push(e([...where, 'agents'], `${n}: ${aid} 정원 ${a.passengerCapacity}명 < 요청당 최대 인원 ${svc.drt.maxPartySize}명`));
      if (svc && fits) for (const g of oddGaps(a, svc)) errs.push(e([...where, 'agents'], `${n}: ${aid} ODD 불일치: ${g}`));
      const mine = slots(en);
      const hit = mine.flatMap(([d, s, t]) => (used.get(aid) || []).filter(([d2, s2, t2]) => d === d2 && s < t2 && s2 < t).map((x) => [d, x[3]]))[0];
      if (hit) errs.push(e([...where, 'agents'], `${n}: ${aid}가 항목 ${hit[1] + 1}과 ${DAY_LABEL[hit[0]]}요일 시간대가 겹침`));
      used.set(aid, [...(used.get(aid) || []), ...mine.map(([d, s, t]) => [d, s, t, i])]);
    }
  });
  return errs;
}
