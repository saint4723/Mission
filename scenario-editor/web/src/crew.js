// PBV 노선 서비스: 배차 간격을 지키는 데 필요한 차량 수와, 배정한 차량이 모자라는 때.
// 플랫폼의 계산(mobility-ops의 RoadNetwork, Travel, RouteMissionPlanner.shortage)과 같은 규칙이다.
// 한쪽을 고치면 다른 쪽도 고친다. 두 시험(npm test, RoadDayTest)이 같은 노선에서 같은 값을 확인한다.
import { makeFrame } from './geo.js';
import { DAYS, SERVICE_NEEDS, minutes, slots, oddGaps } from './rules.js';

export const CRUISE = 0.6; // 신호와 정체를 어림한 평균 속도 비율 (mobility.sim.cruise-factor의 기본값)
const DOOR_SEC = 5;
const FAR = 300; // 길까지 이보다 멀면 직선으로 간다 (m)
const NEAR = 30;
const REACH = 30;
const ON_ROAD = 0.5;

// ── 길망에서 PBV가 가장 빨리 가는 길의 시간 ──

// data: road-network/*.json
export function roadNetwork(data) {
  const frame = makeFrame('demo-map');
  const edges = [];
  const byNode = [];
  for (const [from, to, ahead, back, , p] of data.edges) {
    if (!(ahead > 0 || back > 0)) continue; // 보도
    const x = [];
    const y = [];
    const along = [0];
    let lat = 0;
    let lon = 0;
    for (let i = 0; i < p.length / 2; i++) {
      [x[i], y[i]] = frame.toXY((lat += p[2 * i]) / 1e6, (lon += p[2 * i + 1]) / 1e6);
      if (i) along[i] = along[i - 1] + Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
    }
    const k = edges.push({ from, to, ahead, back, x, y, along, length: along.at(-1) }) - 1;
    (byNode[from] ||= []).push(k);
    if (to !== from) (byNode[to] ||= []).push(k);
  }
  return { edges, byNode, trees: new Map() };
}

const kphOf = (e, cap, forward) => Math.min(cap, forward ? e.ahead : e.back);

// 이곳에서 드나들 수 있는 길들
function access(net, x, y) {
  const near = [];
  let min = Infinity;
  net.edges.forEach((e, edge) => {
    let best = null;
    for (let i = 1; i < e.x.length; i++) {
      const dx = e.x[i] - e.x[i - 1];
      const dy = e.y[i] - e.y[i - 1];
      const size = dx * dx + dy * dy;
      const t = size ? Math.min(1, Math.max(0, ((x - e.x[i - 1]) * dx + (y - e.y[i - 1]) * dy) / size)) : 0;
      const off = Math.hypot(x - e.x[i - 1] - t * dx, y - e.y[i - 1] - t * dy);
      if (!best || off < best.off) best = { edge, off, along: e.along[i - 1] + t * (e.along[i] - e.along[i - 1]) };
    }
    if (best && best.off <= FAR + REACH) near.push(best);
    if (best) min = Math.min(min, best.off);
  });
  if (min > FAR) return [];
  const limit = min < ON_ROAD ? min + ON_ROAD : min + REACH;
  return near.filter((a) => a.off <= limit);
}

// 목적지에서 거꾸로 퍼져 나가 갈림길마다 걸리는 시간을 구한다 (Dijkstra). 시간의 단위는 m / (km/h)
function tree(net, x, y, cap) {
  const key = `${x},${y},${cap}`;
  if (net.trees.has(key)) return net.trees.get(key);
  const gates = access(net, x, y);
  const cost = new Float64Array(net.byNode.length).fill(Infinity);
  const heap = [];
  const push = (c, node) => {
    cost[node] = c;
    let i = heap.push([c, node]) - 1;
    for (let up; i && heap[(up = (i - 1) >> 1)][0] > heap[i][0]; i = up) [heap[up], heap[i]] = [heap[i], heap[up]];
  };
  const pop = () => {
    const top = heap[0];
    const last = heap.pop();
    if (heap.length) {
      heap[0] = last;
      for (let i = 0; ; ) {
        let k = 2 * i + 1;
        if (k + 1 < heap.length && heap[k + 1][0] < heap[k][0]) k++;
        if (k >= heap.length || heap[k][0] >= heap[i][0]) break;
        [heap[k], heap[i]] = [heap[i], heap[k]];
        i = k;
      }
    }
    return top;
  };
  for (const g of gates) {
    const e = net.edges[g.edge];
    for (const f of [false, true]) {
      const v = kphOf(e, cap, f);
      const c = g.off / cap + (f ? g.along : e.length - g.along) / v;
      if (v > 0 && c < cost[f ? e.from : e.to]) push(c, f ? e.from : e.to);
    }
  }
  while (heap.length) {
    const [c, node] = pop();
    if (c > cost[node]) continue;
    for (const k of net.byNode[node]) {
      const e = net.edges[k];
      for (const f of [false, true]) {
        const v = kphOf(e, cap, f);
        const from = f ? e.from : e.to;
        if ((f ? e.to : e.from) === node && v > 0 && c + e.length / v < cost[from]) push(c + e.length / v, from);
      }
    }
  }
  const out = { gates, cost };
  if (net.trees.size > 300) net.trees.clear(); // 정류장을 끌면 계속 새 목적지가 생긴다
  net.trees.set(key, out);
  return out;
}

// a에서 b까지 제한 속도를 꽉 채워 달릴 때의 시간(초). 길망이 없거나 길에서 멀면 직선으로 잰다
function driveSeconds(net, cap, a, b) {
  const straight = (Math.hypot(b.x - a.x, b.y - a.y) / cap) * 3.6;
  if (!net || Math.hypot(b.x - a.x, b.y - a.y) <= NEAR) return straight;
  const t = tree(net, b.x, b.y, cap);
  let best = Infinity;
  for (const s of t.gates.length ? access(net, a.x, a.y) : []) {
    const e = net.edges[s.edge];
    for (const f of [true, false]) {
      const v = kphOf(e, cap, f);
      if (v <= 0) continue;
      best = Math.min(best, s.off / cap + (f ? e.length - s.along : s.along) / v + t.cost[f ? e.to : e.from]);
      for (const g of t.gates) {
        if (g.edge === s.edge && (f ? g.along >= s.along : g.along <= s.along)) best = Math.min(best, s.off / cap + Math.abs(g.along - s.along) / v + g.off / cap);
      }
    }
  }
  return best === Infinity ? straight : best * 3.6;
}

// ── 한 회차 ──

// 한 회차에 지나는 곳들. stop이 있으면 정차한다 (TemplateExpander.trip과 같은 순서)
function tripPoints(route) {
  const stops = route.stops;
  const visit = (s) => ({ at: s.location, stop: s });
  const via = (s) => (s.via || []).map((at) => ({ at }));
  const out = [visit(stops[0])];
  for (let i = 1; i < stops.length; i++) out.push(...via(stops[i - 1]), visit(stops[i]));
  if (route.shape === 'round-trip' && route.returnStops) route.returnStops.forEach((s, i, all) => out.push(...(i ? via(all[i - 1]) : []), visit(s)));
  else if (route.shape === 'round-trip') for (let i = stops.length - 2; i >= 0; i--) out.push(...via(stops[i]).reverse(), visit(stops[i]));
  else if (route.shape === 'loop') out.push(...via(stops.at(-1)), visit(stops[0]));
  else out.push({ at: stops[0].location }); // 편도는 빈 차로 기점에 돌아온다
  return out;
}

const trips = new WeakMap(); // 길망 → 노선 모양·속도 → 초
const noRoads = {};

// 차량 한 대가 한 회차를 돌고 다음 회차를 떠날 수 있을 때까지의 시간(초)
export function tripSeconds(route, kph, net) {
  const memo = trips.get(net || noRoads) || new Map();
  trips.set(net || noRoads, memo);
  const key = JSON.stringify([route.shape, route.defaultDwellSec, route.stops, route.returnStops, kph]);
  if (!memo.has(key)) {
    let ms = 0;
    let last = null;
    for (const { at, stop } of tripPoints(route)) {
      if (last) ms += Math.round((driveSeconds(net, kph, last, at) / CRUISE) * 1000);
      if (stop) ms += (2 * DOOR_SEC + (stop.dwellSec ?? route.defaultDwellSec ?? 30)) * 1000;
      last = at;
    }
    if (memo.size > 300) memo.clear();
    memo.set(key, Math.floor(ms / 1000));
  }
  return memo.get(key);
}

// ── 필요한 차량 수와 모자라는 때 ──

const dayMs = 86400000;
const iso = (ms) => new Date(ms).toISOString().slice(0, 10);

// 그날 그 시간대의 회차 출발 시각 (분)
export function departures(h, headway) {
  const out = [];
  const from = minutes(h.from);
  for (let i = 0; from + headway * i <= minutes(h.to) + 1e-6 && from + headway * i < 1440; i++) out.push(from + headway * i);
  return out;
}

// svc: PBV 노선 서비스, assignments: 할당 문서들, today: YYYY-MM-DD (이미 끝난 기간은 보지 않는다)
// 돌려주는 값: 아직 계산할 수 없으면 null, 아니면
//   { minutes 한 회차(분), need 필요한 차량 수, pool 등록된 차량 중 조건에 맞는 차량 수, planned 앞으로의 배정이 있는지,
//     gaps: [{ days, from, to, need, have, minHeadway }] 배정한 차량이 모자라는 출발 시각들 }
export function crewPlan(svc, registry, assignments, net, today) {
  const block = svc.pbvRoute || {};
  const route = registry.routes.get(block.route);
  const headway = block.headwayMin;
  const hours = (svc.hours || []).filter((h) => h.from && h.to && h.days?.length && minutes(h.from) < minutes(h.to));
  if (!(headway > 0) || !hours.length || !(route?.stops?.length >= 2)) return null;

  const id = svc.metadata?.id;
  const fits = (a) =>
    a?.type === 'pbv' && SERVICE_NEEDS.pbvRoute.pbv.every((c) => (a.capabilities || []).includes(c)) && (a.passengerCapacity || 0) >= (block.minPassengerCapacity || 0) && !oddGaps(a, svc).length;
  const limit = registry.zones.get(route.odd)?.maxSpeedKph ?? Infinity;
  // 차량마다 속도가 다르면 가장 느린 차량을 기준으로 잡는다
  const minutesWith = (agents) => tripSeconds(route, Math.min(limit, ...(agents.length ? agents : [{}]).map((a) => a.odd?.maxSpeedKph ?? 30)), net) / 60;
  const needOf = (min, n) => Math.min(n, Math.ceil(min / headway));

  const files = assignments
    .filter((d) => /^\d{4}-\d\d-\d\d$/.test(d.validFrom) && /^\d{4}-\d\d-\d\d$/.test(d.validTo) && d.validFrom <= d.validTo && d.validTo >= today)
    .map((d) => ({ ...d, entries: (d.entries || []).filter((e) => e.service?.kind === 'pbvRoute' && e.service.ref === id) }))
    .filter((d) => d.entries.length);
  const assigned = [...new Set(files.flatMap((d) => d.entries.flatMap((e) => e.agents || [])))].map((a) => registry.agents.get(a)).filter(fits);
  const pool = [...registry.agents.values()].filter(fits);
  const min = minutesWith(assigned.length ? assigned : pool);
  const need = Math.max(...hours.map((h) => needOf(min, departures(h, headway).length)));

  // 배정이 바뀌는 날마다 구간을 나누고, 구간마다 요일을 한 번씩 본다
  const cuts = [...new Set(files.flatMap((d) => [d.validFrom < today ? today : d.validFrom, iso(Date.parse(d.validTo) + dayMs)]))].sort();
  const gaps = new Map();
  for (let c = 0; c + 1 < cuts.length; c++) {
    const active = files.filter((d) => d.validFrom <= cuts[c] && d.validTo >= cuts[c]).flatMap((d) => d.entries);
    if (!active.length) continue;
    for (let n = 0; n < 7; n++) {
      const date = Date.parse(cuts[c]) + n * dayMs;
      if (iso(date) >= cuts[c + 1]) break;
      const day = DAYS[(new Date(date).getUTCDay() + 6) % 7];
      const agentsAt = (t) => [...new Set(active.filter((e) => slots(e).some(([d, s, u]) => d === day && t >= s && t < u)).flatMap((e) => e.agents || []))].sort();
      for (const h of hours) {
        if (!h.days.includes(day)) continue;
        const runs = []; // 배정된 차량이 같은 동안의 회차들
        for (const t of departures(h, headway)) {
          const ids = agentsAt(t);
          if (runs.at(-1)?.ids.join() === ids.join()) runs.at(-1).times.push(t);
          else runs.push({ ids, times: [t] });
        }
        for (const { ids, times } of runs) {
          const crew = ids.map((a) => registry.agents.get(a)).filter(fits);
          const cycle = crew.length ? minutesWith(crew) : min;
          const g = { from: times[0], to: times.at(-1), need: needOf(cycle, times.length), have: crew.length, minHeadway: crew.length ? Math.ceil(cycle / crew.length) : null };
          if (g.have >= g.need) continue;
          const key = JSON.stringify(g);
          if (!gaps.has(key)) gaps.set(key, { ...g, days: [] });
          if (!gaps.get(key).days.includes(day)) gaps.get(key).days.push(day);
        }
      }
    }
  }
  return {
    minutes: min,
    need,
    pool: pool.length,
    planned: files.length > 0,
    gaps: [...gaps.values()].map((g) => ({ ...g, days: DAYS.filter((d) => g.days.includes(d)) })),
  };
}
