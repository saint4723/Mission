// 브라우저 검증기. tools/validate.py와 같은 순서로 1) JSON Schema 2) 의미 검증을 한다.
// 노선·임무 명세 의미 검증은 tools/editor/src/validate.js, 서비스 규칙은 rules.js(= tools/service_rules.py)와 같다.
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import localizeKo from 'ajv-i18n/localize/ko/index.js';
import { buildRegistry, checkFleet, checkService, checkAssignment, checkOdd } from './rules.js';

export const KIND_TO_SCHEMA = {
  MissionTemplate: 'mission-template.schema.json',
  MissionSpec: 'mission-spec.schema.json',
  Route: 'route.schema.json',
  Fleet: 'fleet.schema.json',
  ServiceConfig: 'service-config.schema.json',
  Assignment: 'assignment.schema.json',
  OddZoneSet: 'odd-zones.schema.json',
  RelayHubSet: 'relay-hubs.schema.json',
  LockerSet: 'lockers.schema.json',
  TransferPointSet: 'transfer-points.schema.json',
};
const COMMON_ID = 'https://github.com/saint4723/Mission/spec/schema/common.schema.json';

export function createValidator(schemas) {
  const ajv = new Ajv2020({ allErrors: true, strict: false });
  addFormats(ajv);
  for (const s of Object.values(schemas)) ajv.addSchema(s);
  const compiled = {};
  const kindValidator = (kind) => {
    const file = KIND_TO_SCHEMA[kind];
    if (!file || !schemas[file]) return null;
    return (compiled[kind] ||= ajv.getSchema(schemas[file].$id));
  };
  const locationOk = ajv.getSchema(COMMON_ID + '#/$defs/location');
  const parcelOk = ajv.getSchema(COMMON_ID + '#/$defs/parcel');

  // ctx: buildContext()의 결과
  function validate(doc, ctx) {
    if (!doc || typeof doc !== 'object' || Array.isArray(doc)) return [err([], '문서가 YAML 맵이 아님')];
    const v = kindValidator(doc.kind);
    if (!v) return [err(['kind'], `알 수 없는 문서 종류: ${doc.kind}`)];
    if (!v(doc)) return schemaErrors(v.errors);
    switch (doc.kind) {
      case 'Route':
        return dupIds(doc.stops, ['stops'], '정류장 id 중복');
      case 'Fleet':
        return checkFleet(doc, ctx.registry);
      case 'OddZoneSet':
        return checkOdd(doc);
      case 'ServiceConfig':
        return checkService(doc, ctx.registry, ctx.templateNames);
      case 'Assignment':
        return checkAssignment(doc, ctx.registry);
      case 'MissionSpec':
        return checkSpec(doc, ctx, { location: locationOk, parcel: parcelOk });
      default:
        return [];
    }
  }
  return { validate };
}

// 작업 공간 문서들로 참조 문맥을 만든다. docs: [{ doc }]
export function buildContext(docs) {
  const templates = new Map();
  const routes = new Map();
  const transferPoints = new Set();
  for (const { doc } of docs) {
    if (!doc || typeof doc !== 'object') continue;
    if (doc.kind === 'MissionTemplate' && doc.metadata) templates.set(`${doc.metadata.name}@${doc.metadata.version}`, doc);
    if (doc.kind === 'Route' && doc.metadata) routes.set(doc.metadata.id, doc);
    if (doc.kind === 'TransferPointSet') for (const p of doc.points || []) if (p?.id) transferPoints.add(p.id);
  }
  const templateNames = new Set([...templates.values()].map((t) => t.metadata.name));
  return { templates, templateNames, routes, transferPoints, registry: buildRegistry(docs) };
}

// 이름별 최신 버전 템플릿
export function latestTemplate(ctx, name) {
  const cmp = (a, b) => {
    const pa = String(a).split('.').map(Number);
    const pb = String(b).split('.').map(Number);
    for (let i = 0; i < 3; i++) if ((pa[i] || 0) !== (pb[i] || 0)) return (pa[i] || 0) - (pb[i] || 0);
    return 0;
  };
  let best = null;
  for (const t of ctx.templates.values()) if (t.metadata.name === name && (!best || cmp(t.metadata.version, best.metadata.version) > 0)) best = t;
  return best;
}

function err(path, msg) {
  return { path, msg };
}

function dupIds(list, path, what) {
  const ids = (list || []).map((x) => x.id);
  const d = [...new Set(ids.filter((i, k) => ids.indexOf(i) !== k))];
  return d.length ? [err(path, `${what}: ${d.join(', ')}`)] : [];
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
      return typeof v === 'string' && DATE_TIME.test(v);
    case 'routeRef':
      return typeof v === 'string' && ctx.routes.has(v);
    case 'transferPointRef':
      return typeof v === 'string' && ctx.transferPoints.has(v);
    case 'location':
      return sub.location(v);
    case 'parcel':
      return sub.parcel(v);
    default:
      return true;
  }
}

function checkSpec(doc, ctx, sub) {
  const t = doc.template;
  if (!t) return []; // service로 유형만 지정한 주문은 엔진이 템플릿을 고른다
  const tpl = ctx.templates.get(`${t.name}@${t.version}`);
  if (!tpl) return [err(['template'], `템플릿을 찾을 수 없음: ${t.name}@${t.version}`)];
  const errs = [];
  const inputs = tpl.inputs || {};
  const params = doc.params || {};
  for (const [name, spec] of Object.entries(inputs)) {
    if ((spec.required ?? true) && !('default' in spec) && !(name in params)) errs.push(err(['params', name], `필수 파라미터 누락: ${name}`));
  }
  for (const [name, v] of Object.entries(params)) {
    const p = ['params', name];
    const spec = inputs[name];
    if (!spec) {
      errs.push(err(p, `템플릿에 없는 파라미터: ${name}`));
      continue;
    }
    if (!typeOk(spec.type, v, ctx, sub)) {
      errs.push(err(p, { routeRef: `${name}: routes/에 없는 노선 (${v})`, transferPointRef: `${name}: 없는 환적 지점 (${v})` }[spec.type] || `${name}: ${spec.type} 타입이 아님`));
      continue;
    }
    if (spec.enum && !spec.enum.includes(v)) errs.push(err(p, `${name}: 허용 값 [${spec.enum.join(', ')}]에 없음`));
    if (typeof v === 'number') {
      if (spec.minimum !== undefined && v < spec.minimum) errs.push(err(p, `${name}: ${v} < 최솟값 ${spec.minimum}`));
      if (spec.maximum !== undefined && v > spec.maximum) errs.push(err(p, `${name}: ${v} > 최댓값 ${spec.maximum}`));
    }
  }
  return errs;
}

function pointerToPath(p) {
  return p ? p.split('/').slice(1).map((s) => (/^\d+$/.test(s) ? Number(s) : s.replace(/~1/g, '/').replace(/~0/g, '~'))) : [];
}

function schemaErrors(errors) {
  const kept = (errors || []).filter((x) => !['if', 'not', 'allOf'].includes(x.keyword) || x.keyword === 'not');
  localizeKo(kept);
  const out = [];
  const seen = new Set();
  for (const x of kept) {
    let path = pointerToPath(x.instancePath);
    let msg;
    if (x.keyword === 'required') msg = `필수 항목 '${x.params.missingProperty}' 없음`;
    else if (x.keyword === 'additionalProperties') {
      msg = `알 수 없는 항목 '${x.params.additionalProperty}'`;
      path = [...path, x.params.additionalProperty];
    } else if (x.keyword === 'enum') msg = `허용 값: ${x.params.allowedValues.join(', ')}`;
    else if (x.keyword === 'const') msg = `'${x.params.allowedValue}'여야 함`;
    else if (x.keyword === 'not') msg = '함께 쓸 수 없는 항목이 있음 (서비스 유형과 맞지 않는 설정 블록)';
    else msg = x.message;
    const k = path.join('/') + '|' + msg;
    if (!seen.has(k)) {
      seen.add(k);
      out.push(err(path, msg));
    }
  }
  return out;
}
