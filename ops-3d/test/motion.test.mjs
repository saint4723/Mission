// 차량이 두 위치 사이를 길을 따라 움직이는지 (node --test ops-3d/test/motion.test.mjs)
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { toLngLat, distance } from '../src/main/resources/static/geo.js';
import { Roads } from '../src/main/resources/static/roads.js';
import { Motion } from '../src/main/resources/static/motion.js';

const latLon = (p) => toLngLat(p).reverse();
/** ㄱ자 길: (0,0) → (200,0) → (200,200). 차도는 앞으로만 간다 */
function corner() {
  const edge = (a, b, p, q) => {
    const [s, e] = [p, q].map((x) => latLon(x).map((v) => Math.round(v * 1e6)));
    return [a, b, 30, 0, 1, [...s, e[0] - s[0], e[1] - s[1]]];
  };
  return new Roads({ edges: [edge(0, 1, [0, 0], [200, 0]), edge(1, 2, [200, 0], [200, 200])] });
}
const length = (line) => line.slice(1).reduce((sum, p, i) => sum + distance(line[i], p), 0);

test('모퉁이를 가로지르지 않고 길을 따라간다', () => {
  const line = corner().path([50, 0], [200, 150], true);
  assert.ok(Math.abs(length(line) - 300) < 2, String(length(line)));
});
test('PBV는 일방통행을 거꾸로 가지 않고, 로봇은 양쪽으로 다닌다', () => {
  const roads = corner();
  assert.equal(roads.path([200, 150], [50, 0], true).length, 2); // 길을 못 찾으면 직선
  assert.ok(Math.abs(length(roads.path([200, 150], [50, 0], false)) - 300) < 2);
});
test('길에서 멀면 직선으로 간다', () => assert.equal(corner().path([50, 500], [90, 500], true).length, 2));

test('받은 위치까지 정한 시간에 닿고, 도중에 새 위치를 받아도 튀지 않는다', () => {
  const m = new Motion(latLon([50, 0]), corner(), true);
  assert.equal(m.step(0), false);
  m.move(latLon([200, 50]), 0, 1000);
  m.step(500);
  assert.ok(Math.abs(m.xy[0] - 150) < 2 && Math.abs(m.xy[1]) < 2, String(m.xy));
  assert.ok(Math.abs(m.heading) < 0.1);
  const before = m.xy;
  m.move(latLon([200, 150]), 500, 1000);
  m.step(510);
  assert.ok(distance(before, m.xy) < 5);
  m.step(1500);
  assert.ok(distance(m.xy, [200, 150]) < 1);
  assert.equal(m.step(1600), false);
});

test('실제 길망: 가까운 두 곳 사이의 길을 빨리 찾는다', () => {
  const roads = new Roads(JSON.parse(readFileSync(new URL('../../YAML/road-network/sejong.json', import.meta.url), 'utf8')));
  let found = 0, slowest = 0;
  const spots = roads.edges.filter((e) => e.ahead && e.back && e.length > 50).slice(0, 4000).filter((_, i) => i % 20 === 0);
  for (const e of spots) {
    const from = e.line[0], next = roads.at.get(e.b).find((o) => o !== e && o.ahead && o.back) ?? e, to = next.line.at(-1);
    const t = performance.now(), line = roads.path(from, to, true);
    slowest = Math.max(slowest, performance.now() - t);
    if (line.length > 2) found++;
    assert.ok(line.every((p) => p.every(Number.isFinite)));
  }
  assert.ok(found > spots.length * 0.95, `${found}/${spots.length}`);
  assert.ok(slowest < 100, `${slowest}ms`);
});
