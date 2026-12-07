// YAML 읽기·쓰기. 주석과 서식을 지키기 위해 yaml 라이브러리의 Document를 그대로 고친다.
// validate.py(PyYAML)와 같게 YAML 1.1 규칙을 쓴다: on/yes/no는 참거짓, 따옴표 없는 날짜는 날짜로 읽힌다.
// 그래서 쓸 때 그런 문자열은 자동으로 따옴표가 붙는다.
import { parseDocument, isMap, isSeq, isScalar, isCollection, visit } from 'yaml';

// PyYAML은 YAML 1.1의 y/n은 참거짓으로 읽지 않는다. 좌표 키 y가 참거짓이 되지 않도록 PyYAML과 맞춘다.
const PY_TRUE = /^(?:yes|Yes|YES|true|True|TRUE|on|On|ON)$/;
const PY_FALSE = /^(?:no|No|NO|false|False|FALSE|off|Off|OFF)$/;
const pyBool = (tags) =>
  tags.map((t) => {
    if (t.tag !== 'tag:yaml.org,2002:bool') return t;
    const isTrue = t.test && t.test.test('true');
    return { ...t, test: isTrue ? PY_TRUE : PY_FALSE };
  });

export const PARSE_OPTS = { version: '1.1', customTags: pyBool };
export const STRINGIFY_OPTS = { lineWidth: 120, minContentWidth: 20, indentSeq: true, flowCollectionPadding: true };

export function parseYaml(text) {
  const doc = parseDocument(text, PARSE_OPTS);
  return doc;
}

export function yamlErrors(doc) {
  return doc.errors.map((e) => ({ path: [], msg: 'YAML 오류: ' + e.message.split('\n')[0] }));
}

// 저장소 관례: 흐름 맵은 { a: 1 }, 흐름 목록은 [a, b]
function seqWithoutPadding(node) {
  if (isSeq(node) && node.flow && !node.__noPad) {
    const orig = node.toString;
    node.toString = function (ctx, ...rest) {
      return orig.call(this, ctx ? { ...ctx, flowCollectionPadding: '' } : ctx, ...rest);
    };
    node.__noPad = true;
  }
  if (isCollection(node)) for (const it of node.items) {
    if (isCollection(it)) seqWithoutPadding(it);
    else if (it && it.value !== undefined) seqWithoutPadding(it.value);
  }
}

// original을 주면 내용이 같은 줄은 원래 모양(줄 끝 주석 정렬 등)을 그대로 쓴다
const norm = (l) => l.replace(/\s+#/, ' #').replace(/\s+$/, '');
export function toText(doc, original) {
  seqWithoutPadding(doc.contents);
  // 새로 넣은 참조식은 저장소 관례대로 큰따옴표로 ("${inputs.x}")
  visit(doc, {
    Scalar(_, n) {
      if (!n.range && typeof n.value === 'string' && n.value.includes('${') && !n.type) n.type = 'QUOTE_DOUBLE';
    },
  });
  const out = doc.toString(STRINGIFY_OPTS);
  if (!original) return out;
  const olines = original.split('\n');
  const orig = new Map();
  for (const l of olines) if (!orig.has(norm(l))) orig.set(norm(l), l);
  // 접힌 블록(>)은 원래 줄바꿈 위치를 되살린다
  const folded = new Map();
  for (let i = 0; i < olines.length; i++) {
    if (!/:\s*>[-+]?\s*(#.*)?$/.test(olines[i])) continue;
    const ind = olines[i].match(/^\s*/)[0].length;
    const body = [];
    for (let j = i + 1; j < olines.length && (olines[j].trim() === '' ? false : olines[j].match(/^\s*/)[0].length > ind); j++) body.push(olines[j]);
    if (body.length > 1) folded.set(body[0].match(/^\s*/)[0] + body.map((x) => x.trim()).join(' '), body);
  }
  const lines = out.split('\n');
  const res = [];
  for (let i = 0; i < lines.length; i++) {
    const l = lines[i];
    if (folded.has(l.trimEnd())) {
      res.push(...folded.get(l.trimEnd()));
      continue;
    }
    // 키 줄 끝 주석이 다음 줄로 내려간 경우 원래대로 한 줄로
    const next = lines[i + 1];
    if (/:\s*$/.test(l) && next && /^\s*#/.test(next)) {
      const joined = orig.get(norm(l.trimEnd() + ' ' + next.trim()));
      if (joined) {
        res.push(joined);
        i++;
        continue;
      }
    }
    res.push(orig.get(norm(l)) ?? l);
  }
  let text = res.join('\n');
  // 문서 끝 주석 앞에 라이브러리가 넣는 빈 줄 (원래 없었으면 뺀다)
  const tail = text.match(/\n\n(#[^\n]*)\n?$/);
  if (tail && !original.includes('\n\n' + tail[1]) && original.includes('\n' + tail[1])) text = text.replace('\n\n' + tail[1], '\n' + tail[1]);
  return text;
}

// path에 value를 쓴다. value가 undefined면 지운다. 빈 객체·목록이 된 부모는 남겨 둔다.
export function setAt(doc, path, value) {
  if (value === undefined) {
    if (doc.hasIn(path)) doc.deleteIn(path);
    return;
  }
  if (!path.length) {
    doc.contents = doc.createNode(value);
    return;
  }
  // 부모가 없으면 만든다
  for (let i = 0; i < path.length - 1; i++) {
    const sub = path.slice(0, i + 1);
    const node = doc.getIn(sub, true);
    if (!isCollection(node)) doc.setIn(sub, doc.createNode(typeof path[i + 1] === 'number' ? [] : {}));
  }
  const cur = doc.getIn(path, true);
  // 같은 스칼라 노드면 값만 바꿔 주석을 지킨다
  if (isScalar(cur) && (value === null || typeof value !== 'object')) {
    cur.value = value;
    // 숫자로 읽힐 문자열 등은 라이브러리가 쓸 때 따옴표를 붙인다
    if (typeof value === 'string' && cur.type && cur.type !== 'PLAIN' && cur.type !== 'QUOTE_DOUBLE' && cur.type !== 'QUOTE_SINGLE') cur.type = undefined;
    return;
  }
  const parent = path.length > 1 ? doc.getIn(path.slice(0, -1), true) : doc.contents;
  // 비어 있는 흐름 스타일 부모(params: {})는 블록 스타일로 펼친다
  if (isCollection(parent) && parent.flow && parent.items.length === 0) parent.flow = false;
  const node = doc.createNode(value);
  // 흐름 스타일({ a: 1 }) 부모 안에서는 새 노드도 흐름 스타일
  if (isCollection(node) && parent && parent.flow) node.flow = true;
  // 값이 모두 스칼라인 작은 객체·목록은 저장소 관례대로 한 줄로 ({ mapId: m, x: 0, y: 0 }, [a, b])
  if (isCollection(node) && isSmallFlat(value)) node.flow = true;
  doc.setIn(path, node);
}

function isSmallFlat(v) {
  const vals = Array.isArray(v) ? v : v && typeof v === 'object' ? Object.values(v) : null;
  return !!vals && vals.length > 0 && vals.length <= 6 && vals.every((x) => x === null || typeof x !== 'object') && JSON.stringify(v).length < 80;
}

// 목록에서 항목을 옮긴다 (주석이 붙은 노드째로)
export function moveItem(doc, listPath, from, to) {
  const seq = doc.getIn(listPath, true);
  if (!isSeq(seq) || to < 0 || to >= seq.items.length) return;
  const [it] = seq.items.splice(from, 1);
  seq.items.splice(to, 0, it);
}

export function insertItem(doc, listPath, index, value) {
  let seq = doc.getIn(listPath, true);
  if (!isSeq(seq)) {
    setAt(doc, listPath, []);
    seq = doc.getIn(listPath, true);
  }
  const node = doc.createNode(value);
  if (isCollection(node) && seq.flow) node.flow = true;
  seq.items.splice(index ?? seq.items.length, 0, node);
}

// 맵의 키 이름을 바꾼다 (순서와 주석 유지)
export function renameKey(doc, mapPath, oldKey, newKey) {
  const map = mapPath.length ? doc.getIn(mapPath, true) : doc.contents;
  if (!isMap(map)) return false;
  if (map.items.some((p) => keyOf(p) === newKey)) return false;
  const pair = map.items.find((p) => keyOf(p) === oldKey);
  if (!pair) return false;
  if (isScalar(pair.key)) pair.key.value = newKey;
  else pair.key = doc.createNode(newKey);
  return true;
}

export function keyOf(pair) {
  return isScalar(pair.key) ? pair.key.value : pair.key;
}

// 노드에 붙은 주석(위쪽 주석 + 줄 끝 주석)
export function commentAt(doc, path) {
  const node = path.length ? doc.getIn(path, true) : doc.contents;
  if (!node) return '';
  return [node.commentBefore, node.comment].filter(Boolean).join(' / ');
}
