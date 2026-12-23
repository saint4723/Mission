// 임무 정의 파일 검증 (tools/validate.py와 같은 규칙을 브라우저에서 실행)
// 1) JSON Schema 검증  2) 스키마로 표현하기 어려운 의미 검증
// 의미 검증은 spec-rules.js에 있다. validate.py를 고치면 그 파일도 같이 고치고 `npm test`로 두 검증기가 같은 결과를 내는지 확인한다.
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import localizeKo from 'ajv-i18n/localize/ko/index.js';
import { checkRelayHubs, checkRoute, checkSpec, checkTemplate, dupIds, err, templateKey } from './spec-rules.js';

export * from './spec-rules.js';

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
