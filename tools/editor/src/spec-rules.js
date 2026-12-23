// 템플릿·주문·노선·중계거점의 의미 검증 (tools/validate.py와 같은 규칙).
// 저작 도구(tools/editor)와 서비스 에디터(scenario-editor/web)가 함께 쓰므로 외부 패키지를 가져오지 않는다.
export const TRANSFER_METHODS = ['staffManual', 'lockerVia', 'robotBoarding', 'direct'];
export const NOTIFY_TARGETS = ['affected', 'operator', 'passengers', 'customer'];
const INPUT_REF = /\$\{inputs\.([a-zA-Z0-9]+)/g;
export function err(path, msg) {
  return { path, msg };
}

function* walkStrings(node, path) {
  if (typeof node === 'string') yield [node, path];
  else if (Array.isArray(node)) for (let i = 0; i < node.length; i++) yield* walkStrings(node[i], [...path, i]);
  else if (node && typeof node === 'object') for (const [k, v] of Object.entries(node)) yield* walkStrings(v, [...path, k]);
}

export function dupIds(list, key, label) {
  const ids = (list || []).map((x) => x.id);
  const dup = [...new Set(ids.filter((i, n) => ids.indexOf(i) !== n))].sort();
  if (!dup.length) return [];
  return ids.flatMap((id, i) => (dup.includes(id) ? [err([key, i, 'id'], `${label}: ${id}`)] : []));
}

export function checkTemplate(doc) {
  const errs = [];
  const tasks = doc.tasks || [];
  errs.push(...dupIds(tasks, 'tasks', '태스크 id 중복'));
  const idset = new Set(tasks.map((t) => t.id));
  tasks.forEach((t, i) => {
    (t.after || []).forEach((a, j) => {
      if (!idset.has(a)) errs.push(err(['tasks', i, 'after', j], `${t.id}.after: 없는 태스크 '${a}'`));
      if (a === t.id) errs.push(err(['tasks', i, 'after', j], `${t.id}.after: 자기 자신을 참조`));
    });
    ((t.sync || {}).with || []).forEach((w, j) => {
      if (!idset.has(w)) errs.push(err(['tasks', i, 'sync', 'with', j], `${t.id}.sync.with: 없는 태스크 '${w}'`));
    });
    const same = (t.assign || {}).sameAgentAs;
    if (same && !idset.has(same)) errs.push(err(['tasks', i, 'assign', 'sameAgentAs'], `${t.id}.assign.sameAgentAs: 없는 태스크 '${same}'`));
  });
  const cyc = findCycles(tasks);
  for (const c of cyc) errs.push(err(['tasks', tasks.findIndex((t) => t.id === c[0]), 'after'], '선후 관계 순환: ' + c.join(' -> ')));
  const declared = new Set(Object.keys(doc.inputs || {}));
  for (const root of ['tasks', 'replicas', 'exceptions']) {
    for (const [s, path] of walkStrings(doc[root] || (root === 'tasks' ? [] : {}), [root])) {
      for (const m of s.matchAll(INPUT_REF)) {
        if (!declared.has(m[1])) errs.push(err(path, `정의되지 않은 입력 참조: \${inputs.${m[1]}}`));
      }
    }
  }
  if ((doc.metadata || {}).transferMethod && !Object.values(doc.inputs || {}).some((v) => v && v.type === 'relayHubRef')) {
    errs.push(err(['metadata', 'transferMethod'], 'metadata.transferMethod가 있는 중계 템플릿에 relayHubRef 입력이 없음'));
  }
  for (const [name, spec] of Object.entries(doc.inputs || {})) {
    if (spec && spec.transferMethod && spec.type !== 'relayHubRef') {
      errs.push(err(['inputs', name, 'transferMethod'], `inputs.${name}.transferMethod: relayHubRef 입력에만 쓸 수 있음`));
    }
  }
  for (const [ev, steps] of Object.entries(doc.exceptions || {})) {
    steps.forEach((st, i) => {
      const tg = st.target;
      if (tg && !idset.has(tg) && !NOTIFY_TARGETS.includes(tg)) errs.push(err(['exceptions', ev, i, 'target'], `exceptions.${ev}: 알 수 없는 target '${tg}'`));
    });
  }
  return errs;
}

// 순환 목록 (validate.py와 같은 DFS)
export function findCycles(tasks) {
  const idset = new Set(tasks.map((t) => t.id));
  const graph = Object.fromEntries(tasks.map((t) => [t.id, (t.after || []).filter((a) => idset.has(a))]));
  const state = {};
  const out = [];
  const visit = (n, path) => {
    if (state[n] === 1) return void out.push([...path, n]);
    if (state[n] === 2) return;
    state[n] = 1;
    for (const m of graph[n] || []) visit(m, [...path, n]);
    state[n] = 2;
  };
  for (const n of Object.keys(graph)) visit(n, []);
  return out;
}

export function checkRoute(doc) {
  return dupIds(doc.stops, 'stops', '정류장 id 중복');
}

// HH:MM-HH:MM의 시작이 끝보다 늦으면 그 시간대는 한 번도 열리지 않는다
function checkHours(item, path, field) {
  return (item[field] || []).flatMap((r, i) => {
    const [from, to] = r.split('-');
    return from < to ? [] : [err([...path, field, i], `${item.id}.${field}: 시작이 끝보다 늦거나 같음 '${r}' (자정을 넘기면 두 줄로 나누어 적음)`)];
  });
}

export function checkLockers(doc) {
  const lockers = doc.lockers || [];
  return [...dupIds(lockers, 'lockers', '무인보관함 id 중복'), ...lockers.flatMap((l, i) => checkHours(l, ['lockers', i], 'operatingHours'))];
}

export function checkRelayHubs(doc, ctx = {}) {
  const hubs = doc.hubs || [];
  const errs = dupIds(hubs, 'hubs', '중계거점 id 중복');
  const lockers = ctx.lockers || new Map();
  const stops = new Set();
  for (const r of (ctx.routes || new Map()).values()) for (const s of [...(r.stops || []), ...(r.returnStops || [])]) if (s && s.id) stops.add(s.id);
  hubs.forEach((h, i) => {
    (h.lockers || []).forEach((lk, j) => {
      if (!lockers.has(lk)) errs.push(err(['hubs', i, 'lockers', j], `${h.id}.lockers: lockers/에 없는 무인보관함 '${lk}'`));
    });
    for (const f of ['staffHours', 'operatingHours']) errs.push(...checkHours(h, ['hubs', i], f));
    if (h.stop && !stops.has(h.stop)) errs.push(err(['hubs', i, 'stop'], `${h.id}.stop: routes/에 없는 정류장 '${h.stop}'`));
  });
  return errs;
}

const DATE_TIME = /^\d{4}-\d{2}-\d{2}[Tt ]\d{2}:\d{2}:\d{2}(\.\d+)?([Zz]|[+-]\d{2}:\d{2})$/;

function typeOk(kind, v, ctx, sub) {
  switch (kind) {
    case 'integer':
      return Number.isInteger(v);
    case 'number':
      return typeof v === 'number';
    case 'boolean':
      return typeof v === 'boolean';
    case 'string':
    case 'zoneRef':
    case 'duration':
      return typeof v === 'string';
    case 'datetime':
      return typeof v === 'string' && DATE_TIME.test(v) && !Number.isNaN(Date.parse(v.replace(' ', 'T')));
    case 'routeRef':
      return typeof v === 'string' && (ctx.routes || new Map()).has(v);
    case 'relayHubRef':
      return typeof v === 'string' && (ctx.relayHubs || new Map()).has(v);
    case 'lockerRef':
      return typeof v === 'string' && (ctx.lockers || new Map()).has(v);
    case 'transferMethod':
      return typeof v === 'string' && TRANSFER_METHODS.includes(v);
    case 'location':
      return sub.location(v);
    case 'parcel':
      return sub.parcel(v);
    default:
      return true;
  }
}

const inputRef = (e) => (typeof e === 'string' ? (e.match(/^\$\{inputs\.([a-zA-Z0-9]+)\}$/) || [])[1] : undefined);

export function templateKey(name, version) {
  return `${name}@${version}`;
}

export const SERVICE_TYPES = ['passenger-transit', 'parcel-delivery', 'transfer-delivery'];

export function checkSpec(doc, ctx, sub) {
  if (doc.service) return checkServiceSpec(doc, ctx, sub);
  const t = doc.template || {};
  const tpl = (ctx.templates || new Map()).get(templateKey(t.name, String(t.version)));
  if (!tpl) return [err(['template'], `템플릿을 찾을 수 없음: ${t.name}@${t.version} (templates/ 확인)`)];
  return checkParams(tpl, doc.params || {}, ctx, sub);
}

const verTuple = (v) => String(v).split('.').map(Number);
const verGt = (a, b) => {
  for (let i = 0; i < 3; i++) if (a[i] !== b[i]) return a[i] > b[i];
  return false;
};

// 이름마다 가장 높은 버전의 템플릿 (validate.py latest_templates와 같음)
export function latestTemplates(templates) {
  const best = new Map();
  for (const tpl of (templates || new Map()).values()) {
    const name = tpl.metadata && tpl.metadata.name;
    const v = verTuple(tpl.metadata && tpl.metadata.version);
    if (!name || v.length !== 3 || v.some(Number.isNaN)) continue;
    if (!best.has(name) || verGt(v, best.get(name)[0])) best.set(name, [v, tpl]);
  }
  return new Map([...best.entries()].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)).map(([n, [, t]]) => [n, t]));
}

export function serviceCandidates(service, templates) {
  const types = (service && service.types) || [];
  const methods = service && service.transferMethods;
  const out = new Map();
  for (const [name, tpl] of latestTemplates(templates)) {
    const m = tpl.metadata || {};
    if (!types.includes(m.serviceType)) continue;
    if (methods && methods.length && m.serviceType === 'transfer-delivery' && !methods.includes(m.transferMethod)) continue;
    out.set(name, tpl);
  }
  return out;
}

function checkServiceSpec(doc, ctx, sub) {
  const service = doc.service;
  const params = doc.params || {};
  if (service.transferMethods && service.transferMethods.length && !(service.types || []).includes('transfer-delivery')) {
    return [err(['service', 'transferMethods'], 'service.transferMethods는 types에 transfer-delivery가 있을 때만 쓸 수 있음')];
  }
  const cands = serviceCandidates(service, ctx.templates);
  if (!cands.size) return [err(['service'], `service 조건에 맞는 템플릿이 없음 (types=${JSON.stringify(service.types)}, transferMethods=${JSON.stringify(service.transferMethods)})`)];
  const known = new Set([...cands.values()].flatMap((t) => Object.keys(t.inputs || {})));
  const errs = Object.keys(params).filter((k) => !known.has(k)).map((k) => err(['params', k], `어느 후보 템플릿에도 없는 파라미터: ${k}`));
  const results = [];
  for (const [name, tpl] of cands) {
    const inputs = tpl.inputs || {};
    const subParams = Object.fromEntries(Object.entries(params).filter(([k]) => k in inputs));
    results.push([name, checkParams(tpl, subParams, ctx, sub)]);
  }
  if (!results.some(([, e]) => e.length === 0)) {
    errs.push(err(['service'], '이 params로 수행할 수 있는 후보 템플릿이 없음'));
    for (const [name, e] of results) for (const x of e) errs.push(err(x.path, `${name}: ${x.msg}`));
  }
  return errs;
}

export function checkParams(tpl, params, ctx, sub) {
  const errs = [];
  const inputs = tpl.inputs || {};
  for (const [name, spec] of Object.entries(inputs)) {
    if ((spec.required ?? true) && !('default' in spec) && !(name in params)) errs.push(err(['params', name], `필수 파라미터 누락: ${name}`));
  }
  for (const [name, v] of Object.entries(params)) {
    const p = ['params', name];
    if (!(name in inputs)) {
      errs.push(err(p, `템플릿에 없는 파라미터: ${name}`));
      continue;
    }
    const spec = inputs[name];
    if (!typeOk(spec.type, v, ctx, sub)) {
      const what = {
        routeRef: 'routes/에 없는 노선',
        relayHubRef: 'relay-hubs/에 없는 중계거점',
        lockerRef: 'lockers/에 없는 무인보관함',
        transferMethod: '환적 방식(staffManual, lockerVia, robotBoarding, direct)이 아님',
      }[spec.type] || `${spec.type} 타입이 아님`;
      errs.push(err(p, `${name}: ${what} (${JSON.stringify(v)})`));
      continue;
    }
    if (spec.enum && !spec.enum.includes(v)) errs.push(err(p, `${name}: ${JSON.stringify(v)}는 허용 값 [${spec.enum.join(', ')}]에 없음`));
    if (typeof v === 'number') {
      if (spec.minimum !== undefined && v < spec.minimum) errs.push(err(p, `${name}: ${v} < 최솟값 ${spec.minimum}`));
      if (spec.maximum !== undefined && v > spec.maximum) errs.push(err(p, `${name}: ${v} > 최댓값 ${spec.maximum}`));
    }
  }
  if (errs.length) return errs;
  // 중계 템플릿의 환적 방식을 고른 중계거점이 지원하는지 (입력의 transferMethod가 있으면 그것)
  const hubs = ctx.relayHubs || new Map();
  const tmethod = (tpl.metadata || {}).transferMethod;
  const lockerHubs = [];
  for (const [name, spec] of Object.entries(inputs)) {
    if (!spec || spec.type !== 'relayHubRef') continue;
    const method = spec.transferMethod || tmethod;
    const hub = hubs.get(params[name]);
    if (!hub || !method) continue;
    if (!(hub.methods || []).includes(method)) {
      errs.push(err(['params', name], `${name}: 중계거점 ${params[name]}은 환적 방식 ${method}를 지원하지 않음 (지원: ${(hub.methods || []).join(', ')})`));
    }
    if (method === 'lockerVia') lockerHubs.push(params[name]);
  }
  // 무인보관함 경유: 고른 보관함이 그 중계거점에 연결되어 있는지
  for (const [name, spec] of Object.entries(inputs)) {
    if (spec && spec.type === 'lockerRef' && name in params && lockerHubs.length) {
      if (!lockerHubs.some((h) => (hubs.get(h).lockers || []).includes(params[name]))) {
        errs.push(err(['params', name], `${name}: 무인보관함 ${params[name]}은 중계거점 ${lockerHubs.join(', ')}에 연결되어 있지 않음`));
      }
    }
  }
  const rep = inputRef((tpl.replicas || {}).count);
  for (const task of tpl.tasks || []) {
    const cnt = inputRef((task.repeat || {}).count);
    if (rep && cnt && Number.isInteger(params[rep]) && Number.isInteger(params[cnt]) && params[cnt] < params[rep]) {
      errs.push(err(['params', cnt], `${cnt}(${params[cnt]})가 ${rep}(${params[rep]})보다 작아 회차를 받지 못하는 차량이 생김`));
    }
  }
  return errs;
}
