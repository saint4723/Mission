// 브라우저 검증기. tools/validate.py와 같은 순서로 1) JSON Schema 2) 의미 검증을 한다.
// 노선·템플릿·임무 명세·중계거점 의미 검증은 tools/editor/src/spec-rules.js를 함께 쓰고, 서비스 규칙은 rules.js(= tools/service_rules.py)와 같다.
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import localizeKo from 'ajv-i18n/localize/ko/index.js';
import { buildRegistry, checkFleet, checkService, checkAssignment, checkOdd } from './rules.js';
import { checkLockers, checkRelayHubs, checkSpec, checkTemplate, dupIds, err } from '../../../tools/editor/src/spec-rules.js';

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
  InfraSet: 'infra.schema.json',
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
        return dupIds(doc.stops, 'stops', '정류장 id 중복');
      case 'MissionTemplate':
        return checkTemplate(doc);
      case 'RelayHubSet':
        return checkRelayHubs(doc, ctx);
      case 'LockerSet':
        return checkLockers(doc);
      case 'InfraSet':
        return dupIds(doc.units, 'units', '이동형 인프라 id 중복');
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
  const relayHubs = new Map();
  const lockers = new Map();
  for (const { doc } of docs) {
    if (!doc || typeof doc !== 'object') continue;
    if (doc.kind === 'MissionTemplate' && doc.metadata) templates.set(`${doc.metadata.name}@${doc.metadata.version}`, doc);
    if (doc.kind === 'Route' && doc.metadata) routes.set(doc.metadata.id, doc);
    if (doc.kind === 'RelayHubSet') for (const h of doc.hubs || []) if (h?.id) relayHubs.set(h.id, h);
    if (doc.kind === 'LockerSet') for (const l of doc.lockers || []) if (l?.id) lockers.set(l.id, l);
  }
  const templateNames = new Set([...templates.values()].map((t) => t.metadata.name));
  return { templates, templateNames, routes, relayHubs, lockers, registry: buildRegistry(docs) };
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
