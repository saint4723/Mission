// 태스크 흐름 그래프 배치: 선후 관계로 열(단계), 같은 에이전트 사슬로 줄을 정한다
import { agentKind } from './agent.js';

export const NW = 168;
export const NH = 52;
const GX = 230;
const GY = 84;

export function layout(tasks) {
  const byId = new Map(tasks.map((t) => [t.id, t]));
  const depth = new Map();
  const calc = (id, seen = new Set()) => {
    if (depth.has(id)) return depth.get(id);
    if (seen.has(id)) return 0; // 순환은 0으로 두고 오류 표시에 맡긴다
    seen.add(id);
    const t = byId.get(id);
    const d = Math.max(0, ...(t?.after || []).filter((a) => byId.has(a)).map((a) => calc(a, seen) + 1));
    depth.set(id, d);
    return d;
  };
  for (const t of tasks) calc(t.id);
  // sync로 묶인 태스크는 같은 열, 뒤따르는 태스크는 앞 태스크보다 오른쪽
  for (let pass = 0; pass < 4; pass++) {
    for (const t of tasks) {
      for (const w of t.sync?.with || []) {
        if (!byId.has(w)) continue;
        const d = Math.max(depth.get(t.id), depth.get(w));
        depth.set(t.id, d);
        depth.set(w, d);
      }
    }
    for (const t of tasks) for (const a of t.after || []) if (byId.has(a) && a !== t.id && depth.get(t.id) <= depth.get(a)) depth.set(t.id, depth.get(a) + 1);
  }
  const laneOf = (t) => {
    let root = t;
    const seen = new Set();
    while (root.assign?.sameAgentAs && byId.has(root.assign.sameAgentAs) && !seen.has(root.id)) {
      seen.add(root.id);
      root = byId.get(root.assign.sameAgentAs);
    }
    return root.id;
  };
  const lanes = [];
  const lane = new Map();
  for (const t of tasks) {
    const key = laneOf(t);
    let i = lanes.indexOf(key);
    if (i < 0) {
      lanes.push(key);
      i = lanes.length - 1;
    }
    lane.set(t.id, i);
  }
  const taken = new Set();
  const nodes = tasks.map((t) => {
    let row = lane.get(t.id);
    const col = Math.min(depth.get(t.id) || 0, 50);
    while (taken.has(`${col},${row}`)) row++;
    taken.add(`${col},${row}`);
    return { ...t, col, row, x: 24 + col * GX, y: 28 + row * GY, kind: agentKind(t, tasks) };
  });
  const width = 48 + Math.max(1, ...nodes.map((n) => n.col + 1)) * GX;
  const height = 56 + Math.max(1, ...nodes.map((n) => n.row + 1)) * GY;
  return { nodes, width, height };
}

export function edgesOf(nodes) {
  const pos = new Map(nodes.map((n) => [n.id, n]));
  const edges = [];
  for (const n of nodes) {
    for (const a of n.after || []) if (pos.has(a)) edges.push({ kind: 'after', from: a, to: n.id });
    if (n.assign?.sameAgentAs && pos.has(n.assign.sameAgentAs)) edges.push({ kind: 'same', from: n.assign.sameAgentAs, to: n.id });
    for (const w of n.sync?.with || []) {
      if (!pos.has(w)) continue;
      const mutual = (pos.get(w).sync?.with || []).includes(n.id);
      if (!mutual || n.id < w) edges.push({ kind: 'sync', from: n.id, to: w, at: n.sync.at, waitMin: n.sync.waitMin, oneSided: !mutual });
    }
  }
  return edges;
}

export function curve(a, b, kind) {
  if (kind === 'sync') {
    const x1 = a.x + NW / 2;
    const x2 = b.x + NW / 2;
    const down = a.row <= b.row;
    const y1 = a.y + (down ? NH : 0);
    const y2 = b.y + (down ? 0 : NH);
    const bend = 0;
    return `M${x1},${y1} C${x1 + bend},${y1 + (y2 - y1) / 3} ${x2 + bend},${y2 - (y2 - y1) / 3} ${x2},${y2}`;
  }
  if (kind === 'same') {
    const x1 = a.x + NW / 2;
    const x2 = b.x + NW / 2;
    const top = Math.min(a.y, b.y) - 22;
    return `M${x1},${a.y} C${x1},${top} ${x2},${top} ${x2},${b.y}`;
  }
  const x1 = a.x + NW;
  const y1 = a.y + NH / 2;
  const x2 = b.x;
  const y2 = b.y + NH / 2;
  if (x2 < x1) {
    const yy = Math.max(y1, y2) + 40;
    return `M${x1},${y1} C${x1 + 40},${yy} ${x2 - 40},${yy} ${x2},${y2}`;
  }
  const mid = (x1 + x2) / 2;
  return `M${x1},${y1} C${mid},${y1} ${mid},${y2} ${x2},${y2}`;
}

export function dragOrigin(n, mode) {
  if (mode === 'after') return { x: n.x + NW, y: n.y + NH / 2 };
  if (mode === 'sync') return { x: n.x + NW / 2, y: n.y + NH };
  return { x: n.x + NW / 2, y: n.y };
}
