// 서버는 차량의 위치를 1초마다 점으로 알려 준다. 그 사이를 직선으로 이으면 차량이 건물을 뚫고 가므로, 길망에서 두 점 사이의 길을 찾아 따라가게 한다.
import { toXY, points, distance } from './geo.js';

const CELL = 150; // 가까운 길을 찾는 칸의 크기(m)
const NEAR = 60; // 길에서 이보다 멀면 길 위에 있지 않은 것으로 본다
const WALK_KPH = 6;

export class Roads {
  constructor(file) {
    this.at = new Map(); // 점 → 이어진 선들
    this.cells = new Map();
    this.edges = file.edges.map(([a, b, ahead, back, walk, flat]) => {
      const line = points(flat).map(toXY), along = [0];
      for (let i = 1; i < line.length; i++) along.push(along[i - 1] + distance(line[i - 1], line[i]));
      return { a, b, ahead, back, walk, line, along, length: along.at(-1) };
    });
    for (const e of this.edges) {
      for (const n of new Set([e.a, e.b])) this.at.has(n) ? this.at.get(n).push(e) : this.at.set(n, [e]);
      for (let i = 1; i < e.line.length; i++) {
        const [p, q] = [e.line[i - 1], e.line[i]];
        for (let x = Math.floor(Math.min(p[0], q[0]) / CELL); x <= Math.floor(Math.max(p[0], q[0]) / CELL); x++)
          for (let y = Math.floor(Math.min(p[1], q[1]) / CELL); y <= Math.floor(Math.max(p[1], q[1]) / CELL); y++) {
            const k = x + ',' + y;
            this.cells.has(k) ? this.cells.get(k).push([e, i]) : this.cells.set(k, [[e, i]]);
          }
      }
    }
  }

  /** 가장 가까운 길 위의 점. 다닐 수 있는 길이 NEAR 안에 없으면 null */
  snap(p, car) {
    let best = null, near = NEAR;
    const cx = Math.floor(p[0] / CELL), cy = Math.floor(p[1] / CELL);
    for (let x = cx - 1; x <= cx + 1; x++)
      for (let y = cy - 1; y <= cy + 1; y++)
        for (const [e, i] of this.cells.get(x + ',' + y) ?? []) {
          if (car ? !e.ahead && !e.back : !e.walk) continue;
          const a = e.line[i - 1], b = e.line[i], dx = b[0] - a[0], dy = b[1] - a[1], size = dx * dx + dy * dy;
          const k = size ? Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / size)) : 0;
          const d = distance(p, [a[0] + dx * k, a[1] + dy * k]);
          if (d < near) (near = d), (best = { e, d: e.along[i - 1] + Math.sqrt(size) * k });
        }
    return best;
  }

  /** from에서 to까지 길을 따라가는 점들(미터 좌표). 길을 못 찾거나 지나치게 돌아가면 직선 */
  path(from, to, car) {
    const direct = [from, to], s = this.snap(from, car), g = this.snap(to, car);
    if (!s || !g) return direct;
    const limit = distance(from, to) * 3 + 300;
    const ways = (e) => (car ? [e.ahead, e.back] : [WALK_KPH, WALK_KPH]);
    if (s.e === g.e && ways(s.e)[g.d >= s.d ? 0 : 1]) return [from, ...part(s.e, s.d, g.d), to];

    // 가장 빨리 가는 길 (Dijkstra). 이동 거리가 limit를 넘으면 그만둔다
    const best = new Map(), queue = [];
    const reach = (node, time, length, before, e, d0, d1) => {
      if (length > limit || (best.get(node)?.time ?? Infinity) <= time) return;
      const v = { node, time, length, before, e, d0, d1 };
      best.set(node, v);
      let i = queue.push(v) - 1; // 가까운 것이 끝에 오게 끼운다. 찾는 범위가 좁아 이것으로 충분하다
      while (i > 0 && queue[i - 1].time < time) (queue[i] = queue[i - 1]), (queue[--i] = v);
    };
    const [sa, sb] = ways(s.e);
    if (sa) reach(s.e.b, (s.e.length - s.d) / sa, s.e.length - s.d, null, s.e, s.d, s.e.length);
    if (sb) reach(s.e.a, s.d / sb, s.d, null, s.e, s.d, 0);
    const [ga, gb] = ways(g.e);
    let end = null;
    const finish = (v, kph, d0, d) => kph && v.length + d <= limit && v.time + d / kph < (end?.time ?? Infinity) && (end = { time: v.time + d / kph, before: v, d0 });
    while (queue.length) {
      const v = queue.pop();
      if (best.get(v.node) !== v) continue;
      if (end && v.time >= end.time) break;
      if (v.node === g.e.a) finish(v, ga, 0, g.d);
      if (v.node === g.e.b) finish(v, gb, g.e.length, g.e.length - g.d);
      for (const e of this.at.get(v.node)) {
        const [ahead, back] = ways(e);
        if (!car && !e.walk) continue;
        if (e.a === v.node && ahead) reach(e.b, v.time + e.length / ahead, v.length + e.length, v, e, 0, e.length);
        if (e.b === v.node && back) reach(e.a, v.time + e.length / back, v.length + e.length, v, e, e.length, 0);
      }
    }
    if (!end) return direct;
    const parts = [part(g.e, end.d0, g.d)];
    for (let v = end.before; v; v = v.before) parts.unshift(part(v.e, v.d0, v.d1));
    return [from, ...parts.flat(), to];
  }
}

/** 선에서 시작부터 d0미터인 곳부터 d1미터인 곳까지. d0이 더 크면 거꾸로 간다 */
function part(e, d0, d1) {
  const [lo, hi] = d0 < d1 ? [d0, d1] : [d1, d0];
  const out = [pointAt(e.line, e.along, lo), ...e.line.filter((_, i) => e.along[i] > lo && e.along[i] < hi), pointAt(e.line, e.along, hi)];
  return d0 < d1 ? out : out.reverse();
}

export function pointAt(line, along, d) {
  let i = 1;
  while (i < line.length - 1 && along[i] < d) i++;
  const a = line[i - 1], b = line[i], k = Math.max(0, Math.min(1, (d - along[i - 1]) / (along[i] - along[i - 1] || 1)));
  return [a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k];
}
