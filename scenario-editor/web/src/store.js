// 작업 공간: 열린 파일 목록, 편집, 실행 취소, 검증 결과. 화면은 subscribe로 바뀜을 받는다.
import { parseYaml, toText } from './yamlio.js';
import { createValidator, buildContext } from './validate.js';
import { sharedIds, unreadRelayFiles } from './rules.js';
import { suggestPath, setDataPrefixFrom } from './kinds.js';
import { DEFAULT_ORIGIN, originFromSample, locationsIn, makeFrame } from './geo.js';

const listeners = new Set();
export const state = {
  files: [], // { path, text, savedText, doc, header, errors(파싱), issues(검증), history, future, isNew }
  active: null, // path
  notice: null, // { kind: 'ok'|'error'|'info', text }
  backend: null, // backend.js의 연결 정보
  origins: loadOrigins(),
};
let validator = null;
let ctx = null;

export function subscribe(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}
function emit() {
  for (const fn of listeners) fn(state);
}
// 작업 공간 밖의 자료(길망)를 다 받아 화면을 다시 그려야 할 때
export const refresh = emit;

export function setSchemas(schemas) {
  validator = createValidator(schemas);
}

export function notify(text, kind = 'info') {
  state.notice = { text, kind, at: Date.now() };
  emit();
}

export const context = () => ctx;
export const activeFile = () => state.files.find((f) => f.path === state.active) || null;
export const isDirty = (f) => f.isNew || f.text !== f.savedText;

function revalidate() {
  const unread = unreadRelayFiles(state.files);
  ctx = buildContext(state.files.filter((f) => !unread.has(f)));
  const shared = sharedIds(state.files.filter((f) => !f.errors.length));
  for (const f of state.files) {
    f.issues = f.errors.length ? f.errors.map((msg) => ({ path: [], msg })) : validator ? [...validator.validate(f.doc, ctx), ...(shared.get(f.path) || [])] : [];
  }
}

// 파일 묶음을 작업 공간으로 연다 (이미 있으면 바꾼다). list: [{ path, text }]
export function loadFiles(list, { replace = false } = {}) {
  if (replace) state.files = [];
  for (const { path, text } of list) {
    const parsed = parseYaml(text);
    const f = { path, text, savedText: text, doc: parsed.doc, header: parsed.header, errors: parsed.errors, history: [], future: [] };
    const i = state.files.findIndex((x) => x.path === path);
    if (i >= 0) state.files[i] = f;
    else state.files.push(f);
  }
  state.files.sort((a, b) => a.path.localeCompare(b.path));
  setDataPrefixFrom(state.files.map((f) => f.path));
  learnOrigins();
  revalidate();
  if (!state.files.some((f) => f.path === state.active)) state.active = null;
  emit();
}

// 새 문서를 작업 공간에 넣는다
export function addDoc(doc, header = '') {
  let path = suggestPath(doc);
  for (let n = 2; state.files.some((f) => f.path === path); n++) path = suggestPath(doc).replace(/\.yaml$/, `-${n}.yaml`);
  const text = toText(doc, header);
  state.files.push({ path, text, savedText: '', doc, header, errors: [], history: [], future: [], isNew: true });
  state.files.sort((a, b) => a.path.localeCompare(b.path));
  state.active = path;
  revalidate();
  emit();
  return path;
}

export function setActive(path) {
  state.active = path;
  emit();
}

// 활성 문서를 고친다. fn(doc)은 doc을 직접 바꾼다
export function edit(fn, path = state.active) {
  const f = state.files.find((x) => x.path === path);
  if (!f || !f.doc) return;
  f.history.push(structuredClone(f.doc));
  if (f.history.length > 200) f.history.shift();
  f.future = [];
  fn(f.doc);
  f.text = toText(f.doc, f.header);
  revalidate();
  emit();
}

export function undo() {
  undoIn(state.active);
}
export function undoIn(path) {
  const f = state.files.find((x) => x.path === path);
  if (!f || !f.history.length) return;
  f.future.push(structuredClone(f.doc));
  f.doc = f.history.pop();
  f.text = toText(f.doc, f.header);
  revalidate();
  emit();
}
export function redo() {
  const f = activeFile();
  if (!f || !f.future.length) return;
  f.history.push(structuredClone(f.doc));
  f.doc = f.future.pop();
  f.text = toText(f.doc, f.header);
  revalidate();
  emit();
}

// YAML 원문을 직접 고쳤을 때
export function replaceText(text) {
  const f = activeFile();
  if (!f) return;
  const parsed = parseYaml(text);
  if (f.doc) f.history.push(structuredClone(f.doc));
  f.text = text;
  f.errors = parsed.errors;
  if (parsed.doc) f.doc = parsed.doc;
  f.header = parsed.header;
  revalidate();
  emit();
}

export function renamePath(oldPath, newPath) {
  const f = state.files.find((x) => x.path === oldPath);
  if (!f || state.files.some((x) => x.path === newPath)) return false;
  f.path = newPath;
  f.isNew = true;
  if (state.active === oldPath) state.active = newPath;
  emit();
  return true;
}

export function markSaved(path) {
  const f = state.files.find((x) => x.path === path);
  if (!f) return;
  f.savedText = f.text;
  f.isNew = false;
  emit();
}

export function closeFile(path) {
  state.files = state.files.filter((f) => f.path !== path);
  if (state.active === path) state.active = null;
  revalidate();
  emit();
}

export function setBackend(b) {
  state.backend = b;
  emit();
}

// ── 지도 원점: 지도(mapId)마다 x=0, y=0의 위경도. 브라우저에 기억한다.
function loadOrigins() {
  try {
    return JSON.parse(localStorage.getItem('mission-editor.origins') || '{}');
  } catch {
    return {};
  }
}
export function setOrigin(mapId, origin) {
  state.origins[mapId] = origin;
  try {
    localStorage.setItem('mission-editor.origins', JSON.stringify(state.origins));
  } catch {}
  emit();
}
// 위경도가 함께 적힌 위치가 있으면 그 지도의 원점을 구해 둔다 (사용자가 정한 원점이 우선)
function learnOrigins() {
  for (const f of state.files) {
    for (const loc of locationsIn(f.doc)) {
      if (!state.origins[loc.mapId] && typeof loc.lat === 'number' && typeof loc.lon === 'number') state.origins[loc.mapId] = { ...originFromSample(loc), learned: true };
    }
  }
}
export function frameFor(mapId) {
  return makeFrame(mapId, state.origins[mapId] || DEFAULT_ORIGIN);
}
// 문서에서 주로 쓰는 지도 id
export function mapIdOf(doc, fallback = 'demo-map') {
  const locs = locationsIn(doc);
  return locs.length ? locs[0].mapId : fallback;
}
