// YAML 읽기·쓰기. validate.py(PyYAML)와 같게 YAML 1.1 규칙을 쓴다.
// 편집은 JS 객체로 하고 저장할 때 다시 쓴다. 파일 맨 위 주석은 지키지만 중간 주석은 사라진다.
import { parseDocument, Document, isMap, isSeq, isScalar, visit } from 'yaml';

// PyYAML은 y/n을 참거짓으로 읽지 않는다. 좌표 키 y가 참거짓이 되지 않도록 맞춘다.
const PY_TRUE = /^(?:yes|Yes|YES|true|True|TRUE|on|On|ON)$/;
const PY_FALSE = /^(?:no|No|NO|false|False|FALSE|off|Off|OFF)$/;
const pyBool = (tags) =>
  tags.map((t) => {
    if (t.tag !== 'tag:yaml.org,2002:bool') return t;
    const isTrue = t.test && t.test.test('true');
    return { ...t, test: isTrue ? PY_TRUE : PY_FALSE };
  });
const OPTS = { version: '1.1', customTags: pyBool };

// 텍스트 → { doc, errors, header }
export function parseYaml(text) {
  const d = parseDocument(text, OPTS);
  const errors = d.errors.map((e) => 'YAML 오류: ' + e.message.split('\n')[0]);
  let doc = null;
  if (!errors.length) {
    // 날짜처럼 보이는 따옴표 없는 값은 문자열로 돌려준다 (편집 화면은 문자열로 다룬다)
    doc = d.toJS({ mapAsMap: false });
    doc = undate(doc);
  }
  return { doc, errors, header: headerOf(text) };
}

function undate(v) {
  if (v instanceof Date) return v.toISOString().slice(0, 10);
  if (Array.isArray(v)) return v.map(undate);
  if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, undate(x)]));
  return v;
}

// 파일 맨 위의 주석 줄들
export function headerOf(text) {
  const lines = [];
  for (const l of (text || '').split('\n')) {
    if (/^\s*#/.test(l)) lines.push(l);
    else break;
  }
  return lines.join('\n');
}

const LOC_KEYS = new Set(['mapId', 'x', 'y', 'theta', 'lat', 'lon']);
const isSmallScalarMap = (n) => isMap(n) && n.items.length <= 6 && n.items.every((p) => isScalar(p.value) && String(p.value.value).length < 40);
const isScalarSeq = (n) => isSeq(n) && n.items.length <= 12 && n.items.every((i) => isScalar(i));

// JS 객체 → 텍스트. 저장소 관례대로 위치·짧은 목록은 한 줄로 쓴다
export function toText(obj, header = '') {
  const d = new Document(obj, { version: '1.1' });
  visit(d, {
    Map(_, n, path) {
      const keys = n.items.map((p) => String(p.key?.value ?? p.key));
      const inSeq = path.some((p) => isSeq(p));
      if ((keys.includes('mapId') && keys.every((k) => LOC_KEYS.has(k))) || (inSeq && isSmallScalarMap(n))) n.flow = true;
    },
    Seq(_, n) {
      if (isScalarSeq(n)) n.flow = true;
    },
    Scalar(_, n) {
      // 시각·날짜·버전처럼 1.1에서 다른 타입으로 읽힐 문자열에는 따옴표를 붙인다
      if (typeof n.value === 'string' && (/^\d{1,2}:\d{2}$/.test(n.value) || /^\d{4}-\d{2}-\d{2}/.test(n.value) || /^\d+\.\d+\.\d+$/.test(n.value) || n.value.includes('${'))) {
        n.type = 'QUOTE_DOUBLE';
      }
    },
  });
  let out = d.toString({ lineWidth: 120, minContentWidth: 20, indentSeq: true, flowCollectionPadding: true });
  // 흐름 목록은 [a, b] (안쪽 공백 없음)
  out = out.replace(/\[ ([^\[\]\n]*?) \]/g, '[$1]');
  // PyYAML은 y를 문자열로 읽으므로 좌표 키 y에 따옴표가 필요 없다
  out = out.replace(/([{,] |^\s*)"y":/gm, '$1y:');
  return (header ? header.replace(/\s+$/, '') + '\n' : '') + out;
}
