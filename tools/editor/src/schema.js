// JSON Schema 탐색 도우미: $ref 풀기, 경로의 스키마 찾기, 새 값의 기본 모양 만들기
export function makeResolver(schemas) {
  const byId = {};
  for (const [file, s] of Object.entries(schemas)) {
    byId[s.$id] = s;
    byId[file] = s;
  }
  // ref를 base 문서 기준으로 풀어 { schema, base }를 돌려준다
  function resolve(schema, base) {
    let guard = 0;
    while (schema && schema.$ref && guard++ < 20) {
      const [file, frag] = schema.$ref.split('#');
      let doc = base;
      if (file) {
        const name = file.split('/').pop();
        doc = byId[name] || byId[file];
      }
      let node = doc;
      for (const seg of (frag || '').split('/').filter(Boolean)) node = node && node[decodeURIComponent(seg)];
      const extra = { ...schema };
      delete extra.$ref;
      schema = node ? { ...node, ...(extra.description ? { description: extra.description } : {}) } : {};
      base = doc;
    }
    return { schema: schema || {}, base };
  }
  return { resolve, byId };
}

// 스칼라 합집합(oneOf/anyOf)의 분기 목록. 객체 분기가 섞이면 null
export function scalarUnion(schema, base, resolve) {
  const list = schema.oneOf || schema.anyOf;
  if (!list) return null;
  const out = list.map((b) => resolve(b, base).schema);
  if (out.some((b) => b.type === 'object' || b.type === 'array' || b.properties)) return null;
  return out;
}

export function defaultFor(schema, base, resolve, depth = 0) {
  ({ schema, base } = resolve(schema, base));
  if (depth > 6) return undefined;
  if ('const' in schema) return schema.const;
  if ('default' in schema) return structuredClone(schema.default);
  if (schema.enum) return schema.enum[0];
  const union = schema.oneOf || schema.anyOf;
  if (union) return defaultFor(union[0], base, resolve, depth + 1);
  switch (schema.type) {
    case 'object': {
      const o = {};
      for (const k of schema.required || []) {
        const v = defaultFor((schema.properties || {})[k] || {}, base, resolve, depth + 1);
        o[k] = v === undefined ? '' : v;
      }
      return o;
    }
    case 'array': {
      const n = schema.minItems || 0;
      return Array.from({ length: n }, () => defaultFor(schema.items || {}, base, resolve, depth + 1) ?? '');
    }
    case 'integer':
    case 'number':
      return schema.minimum ?? (schema.exclusiveMinimum !== undefined ? schema.exclusiveMinimum + 1 : 0);
    case 'boolean':
      return false;
    case 'string':
      return '';
    default:
      return schema.properties ? {} : '';
  }
}

export const pathKey = (path) => path.join('.');
