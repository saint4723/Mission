// 템플릿 태스크 조작: 연결 추가·삭제, 태스크 추가·삭제·이름 바꾸기 (참조를 함께 고친다)
import { isMap, isSeq, isScalar, visit } from 'yaml';
import { setAt, insertItem } from './yamlio.js';
import { findCycles, NOTIFY_TARGETS } from './validate.js';

const tasksOf = (doc) => doc.toJS().tasks || [];
const idxOf = (doc, id) => tasksOf(doc).findIndex((t) => t.id === id);

export function wouldCycle(tasks, from, to) {
  const copy = tasks.map((t) => ({ id: t.id, after: [...(t.after || [])] }));
  const t = copy.find((x) => x.id === to);
  if (!t) return false;
  t.after.push(from);
  return findCycles(copy).length > 0;
}

// from이 끝나야 to가 시작 (to.after에 from 추가)
export function addAfter(doc, from, to) {
  const tasks = tasksOf(doc);
  const i = tasks.findIndex((t) => t.id === to);
  if (i < 0 || from === to) return '같은 태스크끼리는 연결할 수 없습니다.';
  if ((tasks[i].after || []).includes(from)) return `${to}는 이미 ${from} 다음입니다.`;
  if (wouldCycle(tasks, from, to)) return `${from} → ${to}를 연결하면 선후 관계가 순환합니다.`;
  if (tasks[i].after) insertItem(doc, ['tasks', i, 'after'], undefined, from);
  else insertAfterKey(doc, ['tasks', i], 'after', [from], ['title', 'id']);
  return null;
}

export function removeAfter(doc, from, to) {
  const i = idxOf(doc, to);
  const after = tasksOf(doc)[i]?.after || [];
  const j = after.indexOf(from);
  if (j < 0) return;
  if (after.length === 1) setAt(doc, ['tasks', i, 'after'], undefined);
  else doc.deleteIn(['tasks', i, 'after', j]);
}

// 키를 정해진 이웃 키 바로 뒤에 넣어 보기 좋은 순서를 지킨다
export function insertAfterKey(doc, mapPath, key, value, afterKeys) {
  const map = doc.getIn(mapPath, true);
  if (!isMap(map)) return setAt(doc, [...mapPath, key], value);
  const node = doc.createNode(value);
  if (isSeq(node) && value.every((v) => typeof v !== 'object')) node.flow = true;
  if (isMap(node) && Object.keys(value).length <= 2 && Object.values(value).every((v) => typeof v !== 'object')) node.flow = true;
  const pair = doc.createPair(key, node);
  let pos = 0;
  for (const k of afterKeys) {
    const j = map.items.findIndex((p) => (isScalar(p.key) ? p.key.value : p.key) === k);
    if (j >= 0) {
      pos = j + 1;
      break;
    }
  }
  map.items.splice(pos, 0, pair);
}

// 두 태스크의 에이전트가 만나야 함 (양쪽 sync.with에 서로 추가)
export function addSync(doc, a, b, inputs) {
  if (a === b) return '같은 태스크끼리는 연결할 수 없습니다.';
  const tasks = tasksOf(doc);
  const ta = tasks.find((t) => t.id === a);
  const tb = tasks.find((t) => t.id === b);
  if (!ta || !tb) return '태스크를 찾을 수 없습니다.';
  if ((ta.sync?.with || []).includes(b) && (tb.sync?.with || []).includes(a)) return `${a}와 ${b}는 이미 동기 연결되어 있습니다.`;
  const at = ta.sync?.at || tb.sync?.at || defaultMeetingPoint(inputs);
  const waitMin = ta.sync?.waitMin ?? tb.sync?.waitMin;
  for (const [t, other] of [
    [ta, b],
    [tb, a],
  ]) {
    const i = tasks.indexOf(t);
    if (t.sync) {
      if (!(t.sync.with || []).includes(other)) insertItem(doc, ['tasks', i, 'sync', 'with'], undefined, other);
    } else {
      const s = { with: [other], at };
      if (waitMin !== undefined) s.waitMin = waitMin;
      insertAfterKey(doc, ['tasks', i], 'sync', s, ['assign', 'after', 'title', 'id']);
      const w = doc.getIn(['tasks', i, 'sync', 'with'], true);
      if (w) w.flow = true;
      const sm = doc.getIn(['tasks', i, 'sync'], true);
      if (sm) sm.flow = false;
    }
  }
  return null;
}

export function defaultMeetingPoint(inputs = {}) {
  const e = Object.entries(inputs);
  const pick = e.find(([, v]) => v?.type === 'transferPointRef') || e.find(([, v]) => v?.type === 'location');
  return pick ? `\${inputs.${pick[0]}}` : '${inputs.meetingPoint}';
}

export function removeSync(doc, a, b) {
  const tasks = tasksOf(doc);
  for (const [x, other] of [
    [a, b],
    [b, a],
  ]) {
    const i = tasks.findIndex((t) => t.id === x);
    const w = tasks[i]?.sync?.with || [];
    const j = w.indexOf(other);
    if (j < 0) continue;
    if (w.length === 1) setAt(doc, ['tasks', i, 'sync'], undefined);
    else doc.deleteIn(['tasks', i, 'sync', 'with', j]);
  }
}

// to를 from과 같은 에이전트가 수행
export function setSameAgent(doc, from, to) {
  if (from === to) return '같은 태스크끼리는 연결할 수 없습니다.';
  const i = idxOf(doc, to);
  if (i < 0) return '태스크를 찾을 수 없습니다.';
  const t = tasksOf(doc)[i];
  if (t.assign) setAt(doc, ['tasks', i, 'assign', 'sameAgentAs'], from);
  else insertAfterKey(doc, ['tasks', i], 'assign', { sameAgentAs: from }, ['after', 'title', 'id']);
  return null;
}
export function removeSameAgent(doc, to) {
  const i = idxOf(doc, to);
  const t = tasksOf(doc)[i];
  if (!t?.assign) return;
  if (Object.keys(t.assign).length === 1) setAt(doc, ['tasks', i, 'assign'], undefined);
  else setAt(doc, ['tasks', i, 'assign', 'sameAgentAs'], undefined);
}

export function uniqueTaskId(doc, base = 'new-task') {
  const ids = new Set(tasksOf(doc).map((t) => t.id));
  if (!ids.has(base)) return base;
  for (let n = 2; ; n++) if (!ids.has(`${base}-${n}`)) return `${base}-${n}`;
}

export function addTask(doc, { after, like } = {}) {
  const tasks = tasksOf(doc);
  const id = uniqueTaskId(doc);
  const src = tasks.find((t) => t.id === (like || after)) || tasks[0];
  const t = { id, title: '새 태스크' };
  if (after) t.after = [after];
  if (after && src?.assign?.sameAgentAs) t.assign = { sameAgentAs: src.assign.sameAgentAs };
  else if (after && src) t.assign = { sameAgentAs: src.id };
  t.requires = src ? [...src.requires.filter((r) => r.startsWith('navigate.'))] : ['navigate.road'];
  if (!t.requires.length) t.requires = ['navigate.road'];
  t.actions = [{ action: 'navigate', params: { to: '${inputs.destination}' } }];
  insertItem(doc, ['tasks'], undefined, t);
  for (const k of ['after', 'requires']) {
    const n = doc.getIn(['tasks', tasks.length, k], true);
    if (n) n.flow = true;
  }
  const a = doc.getIn(['tasks', tasks.length, 'assign'], true);
  if (a) a.flow = true;
  const p = doc.getIn(['tasks', tasks.length, 'actions', 0, 'params'], true);
  if (p) p.flow = true;
  return id;
}

export function deleteTask(doc, id) {
  const tasks = tasksOf(doc);
  for (const t of tasks) {
    if ((t.after || []).includes(id)) removeAfter(doc, id, t.id);
    if ((t.sync?.with || []).includes(id)) removeSync(doc, id, t.id);
    if (t.assign?.sameAgentAs === id) removeSameAgent(doc, t.id);
  }
  const ex = doc.toJS().exceptions || {};
  for (const [ev, steps] of Object.entries(ex)) {
    for (let j = steps.length - 1; j >= 0; j--) if (steps[j].target === id) setAt(doc, ['exceptions', ev, j, 'target'], 'affected');
  }
  const i = idxOf(doc, id);
  if (i >= 0) doc.deleteIn(['tasks', i]);
}

// 태스크 id 변경: after, sync.with, sameAgentAs, 예외 target, ${tasks.<id>.…} 참조까지 함께
export function renameTask(doc, oldId, newId) {
  if (!newId || oldId === newId) return null;
  if (!/^[a-z][a-z0-9]*(-[a-z0-9]+)*$/.test(newId)) return `태스크 id는 소문자 kebab-case여야 합니다: ${newId}`;
  if (idxOf(doc, newId) >= 0) return `이미 있는 태스크 id입니다: ${newId}`;
  const i = idxOf(doc, oldId);
  if (i < 0) return null;
  setAt(doc, ['tasks', i, 'id'], newId);
  const refPaths = [];
  tasksOf(doc).forEach((t, k) => {
    (t.after || []).forEach((a, j) => a === oldId && refPaths.push(['tasks', k, 'after', j]));
    (t.sync?.with || []).forEach((a, j) => a === oldId && refPaths.push(['tasks', k, 'sync', 'with', j]));
    if (t.assign?.sameAgentAs === oldId) refPaths.push(['tasks', k, 'assign', 'sameAgentAs']);
  });
  for (const [ev, steps] of Object.entries(doc.toJS().exceptions || {})) steps.forEach((s, j) => s.target === oldId && refPaths.push(['exceptions', ev, j, 'target']));
  for (const p of refPaths) setAt(doc, p, newId);
  const needle = `\${tasks.${oldId}.`;
  visit(doc, {
    Scalar(_, node) {
      if (typeof node.value === 'string' && node.value.includes(needle)) node.value = node.value.split(needle).join(`\${tasks.${newId}.`);
    },
  });
  return null;
}

export const EXCEPTION_TARGETS = NOTIFY_TARGETS;
