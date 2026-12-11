// 임무 정의 파일 검증 (tools/validate.py와 같은 규칙을 브라우저에서 실행)
// 1) JSON Schema 검증  2) 스키마로 표현하기 어려운 의미 검증
// validate.py를 고치면 이 파일도 같이 고치고 `npm test`로 두 검증기가 같은 결과를 내는지 확인한다.
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import localizeKo from 'ajv-i18n/localize/ko/index.js';

export const KIND_TO_SCHEMA = {
  MissionTemplate: 'mission-template.schema.json',
  MissionSpec: 'mission-spec.schema.json',
  Route: 'route.schema.json',
  RelayHubSet: 'relay-hubs.schema.json',
  LockerSet: 'lockers.schema.json',
};
export const KIND_LABEL = {
  MissionTemplate: '임무 템플릿',
  MissionSpec: '임무 명세(주문)',
  Route: '노선',
  RelayHubSet: '중계거점 목록',
  LockerSet: '무인보관함 목록',
};
export const TRANSFER_METHODS = ['staffManual', 'lockerVia', 'robotBoarding', 'direct'];
export const NOTIFY_TARGETS = ['affected', 'operator', 'passengers', 'customer'];
const INPUT_REF = /\$\{inputs\.([a-zA-Z0-9]+)/g;
const COMMON_ID = 'https://github.com/saint4723/Mission/spec/schema/common.schema.json';

// schemas: { 'common.schema.json': {...}, ... }
export function createValidator(schemas) {
  const ajv = new Ajv2020({ allErrors: true, strict: false, verbose: true });
  addFormats(ajv);
  for (const s of Object.values(schemas)) ajv.addSchema(s);
  const byName = {};
  for (const [file, s] of Object.entries(schemas)) byName[file] = s;
  const compiled = {};
  const getKind = (kind) => {
    if (!compiled[kind]) compiled[kind] = ajv.getSchema(byName[KIND_TO_SCHEMA[kind]].$id);
    return compiled[kind];
  };
  const sub = {
    location: ajv.getSchema(COMMON_ID + '#/$defs/location'),
    parcel: ajv.getSchema(COMMON_ID + '#/$defs/parcel'),
  };

  // doc: YAML을 JS로 읽은 값. ctx: { templates: Map('name@ver' → doc), routes: Map(id → doc), relayHubs: Map(id → hub), lockers: Map(id → locker) }
  function validate(doc, ctx = {}) {
    if (!doc || typeof doc !== 'object' || Array.isArray(doc) || !KIND_TO_SCHEMA[doc.kind]) {
      return [err([], `kind는 ${Object.keys(KIND_TO_SCHEMA).sort().join(', ')} 중 하나여야 함`)];
    }
    const v = getKind(doc.kind);
    if (!v(doc)) return schemaErrors(v.errors); // 구조가 틀리면 의미 검증은 생략 (validate.py와 같음)
    if (doc.kind === 'MissionTemplate') return checkTemplate(doc);
    if (doc.kind === 'Route') return checkRoute(doc);
    if (doc.kind === 'RelayHubSet') return checkRelayHubs(doc, ctx);
    if (doc.kind === 'LockerSet') return dupIds(doc.lockers, 'lockers', '무인보관함 id 중복');
    return checkSpec(doc, ctx, sub);
  }
  return { validate, ajv, schemas: byName };
}

function err(path, msg) {
  return { path, msg };
}

function pointerToPath(p) {
  if (!p) return [];
  return p.split('/').slice(1).map((s) => {
    const t = s.replace(/~1/g, '/').replace(/~0/g, '~');
    return /^\d+$/.test(t) ? Number(t) : t;
  });
}

function describeBranch(b) {
  if (!b) return '?';
  if (b.required && !b.type && !b.$ref) return `'${b.required.join("', '")}' 항목 하나만`;
  if (b.$ref) return /expression$/.test(b.$ref) ? '${…} 참조식' : b.$ref.split('/').pop();
  if (b.enum) return b.enum.join('/');
  const t = { integer: '정수', number: '숫자', string: '문자열', boolean: '참/거짓', object: '객체', array: '목록' }[b.type] || b.type;
  let range = '';
  if (b.minimum !== undefined || b.maximum !== undefined) range = `(${b.minimum ?? ''}~${b.maximum ?? ''})`;
  if (b.pattern) return `${t}(형식 ${b.pattern})`;
  return t + range;
}

function schemaErrors(errors) {
  errors = errors || [];
  // oneOf/anyOf 실패는 하위 분기 오류를 묶어 한 줄로
  const combos = errors.filter((e) => e.keyword === 'oneOf' || e.keyword === 'anyOf');
  const drop = new Set();
  for (const c of combos) {
    for (const e of errors) {
      if (e !== c && e.instancePath === c.instancePath && e.schemaPath.startsWith(c.schemaPath.replace(/\/(oneOf|anyOf)$/, '/$1/'))) drop.add(e);
    }
  }
  const kept = errors.filter((e) => !drop.has(e));
  localizeKo(kept);
  const out = [];
  const seen = new Set();
  for (const e of kept) {
    let path = pointerToPath(e.instancePath);
    let msg;
    switch (e.keyword) {
      case 'required':
        msg = `필수 항목 '${e.params.missingProperty}' 없음`;
        break;
      case 'additionalProperties':
        msg = `알 수 없는 항목 '${e.params.additionalProperty}'`;
        path = [...path, e.params.additionalProperty];
        break;
      case 'enum':
        msg = `허용 값: ${e.params.allowedValues.join(', ')}`;
        break;
      case 'const':
        msg = `'${e.params.allowedValue}'여야 함`;
        break;
      case 'pattern':
        msg = e.parentSchema?.description ? `형식이 맞지 않음: ${e.parentSchema.description}` : `형식이 맞지 않음 (${e.params.pattern})`;
        break;
      case 'type':
        msg = `${describeBranch({ type: e.params.type })}이어야 함`;
        break;
      case 'oneOf':
      case 'anyOf':
        msg = `다음 중 하나여야 함: ${(e.schema || []).map(describeBranch).join(' | ')}`;
        break;
      case 'format':
        msg = e.params.format === 'date-time' ? '날짜시간 형식이어야 함 (예: 2027-03-02T14:00:00+09:00)' : `${e.params.format} 형식이 아님`;
        break;
      case 'propertyNames':
        continue; // 하위 오류(pattern/enum)가 따로 나온다
      default:
        msg = e.message;
    }
    if (e.keyword !== 'additionalProperties' && e.propertyName !== undefined) {
      path = [...path, e.propertyName];
      msg = `이름 '${e.propertyName}': ${msg}`;
    }
    const k = path.join('/') + '|' + msg;
    if (!seen.has(k)) {
      seen.add(k);
      out.push(err(path, msg));
    }
  }
  return out;
}

function* walkStrings(node, path) {
  if (typeof node === 'string') yield [node, path];
  else if (Array.isArray(node)) for (let i = 0; i < node.length; i++) yield* walkStrings(node[i], [...path, i]);
  else if (node && typeof node === 'object') for (const [k, v] of Object.entries(node)) yield* walkStrings(v, [...path, k]);
}

function dupIds(list, key, label) {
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

// 저장소 파일 묶음에서 검증 문맥(템플릿·노선·중계거점·무인보관함)을 만든다. docs: [{ path, data }]
export function buildContext(docs) {
  const templates = new Map();
  const routes = new Map();
  const relayHubs = new Map();
  const lockers = new Map();
  const zones = new Set();
  for (const { data, path } of docs) {
    if (!data || typeof data !== 'object') continue;
    if (data.kind === 'MissionTemplate' && data.metadata) templates.set(templateKey(data.metadata.name, String(data.metadata.version)), data);
    if (data.kind === 'Route' && data.metadata) {
      routes.set(data.metadata.id, data);
      if (typeof data.odd === 'string') zones.add(data.odd);
    }
    if (data.kind === 'RelayHubSet') {
      for (const h of data.hubs || []) {
        if (h && h.id) {
          relayHubs.set(h.id, { ...h, file: path });
          if (h.roadZone) zones.add(h.roadZone);
          if (h.sidewalkZone) zones.add(h.sidewalkZone);
        }
      }
    }
    if (data.kind === 'LockerSet') {
      for (const lk of data.lockers || []) {
        if (lk && lk.id) {
          lockers.set(lk.id, { ...lk, file: path });
          if (lk.zone) zones.add(lk.zone);
        }
      }
    }
  }
  return { templates, routes, relayHubs, lockers, zones };
}
