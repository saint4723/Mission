// 배차 간격에 필요한 차량 수(src/crew.js)를 확인한다. 한 회차의 시간은 플랫폼 서버의 RoadDayTest와 같은 값이어야 한다.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { parseYaml } from '../src/yamlio.js';
import { buildRegistry } from '../src/rules.js';
import { roadNetwork, tripSeconds, crewPlan, departures } from '../src/crew.js';

const ROOT = new URL('../../../', import.meta.url);
const read = (p) => readFileSync(new URL(p, ROOT), 'utf8');
const load = (p) => parseYaml(read(`mobility-ops/src/test/resources/repo/YAML/${p}`)).doc;
const net = roadNetwork(JSON.parse(read(existsSync(new URL('YAML/road-network/sejong.json', ROOT)) ? 'YAML/road-network/sejong.json' : 'road-network/sejong.json')));
const route = load('routes/route-demo-01.yaml');
const zones = load('odd/sejong-odd.yaml');
const fleet = load('fleet/sejong-fleet.yaml');
const service = load('services/pbv-weekday-commute.yaml');
const TODAY = '2027-03-02';

// 한 회차 29.4분(50km/h), 33.8분(40km/h)인 노선
function plan(entries, { headway = 15, today = TODAY, period = ['2027-03-01', '2027-03-31'], more = [], hours } = {}) {
  const svc = structuredClone(service);
  svc.pbvRoute.headwayMin = headway;
  if (hours) svc.hours = hours;
  const doc = (list, [validFrom, validTo]) => ({ kind: 'Assignment', validFrom, validTo, entries: list.map((e) => ({ service: { kind: 'pbvRoute', ref: svc.metadata.id }, ...e })) });
  return crewPlan(svc, buildRegistry([route, zones, fleet, svc].map((d) => ({ doc: d }))), [doc(entries, period), ...more.map(([l, p]) => doc(l, p))], net, today);
}
const WEEK = ['mon', 'tue', 'wed', 'thu', 'fri'];

test('한 회차의 시간이 플랫폼과 같다', () => {
  assert.deepEqual([30, 40, 50].map((k) => tripSeconds(route, k, net)), [2448, 2029, 1763]);
});

test('배차 간격이 짧으면 차량이 더 필요하다', () => {
  assert.deepEqual([30, 15, 10, 5].map((headway) => plan([{ agents: ['PBV-01'] }], { headway }).need), [1, 2, 3, 6]);
});

test('회차가 적으면 회차 수보다 많이 필요하지 않다', () => {
  assert.equal(plan([{ agents: ['PBV-01'] }], { headway: 5, hours: [{ days: ['mon'], from: '07:00', to: '07:05' }] }).need, 2);
});

test('막차 시각까지 출발한다', () => {
  assert.deepEqual(departures({ from: '09:00', to: '09:30' }, 15), [540, 555, 570]);
  assert.deepEqual(departures({ from: '09:00', to: '09:29' }, 15), [540, 555]);
});

test('배정이 모자라면 언제 몇 대가 모자라는지 알린다', () => {
  const p = plan([{ agents: ['PBV-01'], from: '06:30', to: '10:00' }]);
  assert.deepEqual(p.gaps, [{ from: 390, to: 585, need: 2, have: 1, minHeadway: 30, days: WEEK }]);
  assert.deepEqual(plan([{ agents: ['PBV-01', 'PBV-02'], from: '06:30', to: '10:00' }]).gaps, []);
});

test('배정이 없는 시간대와 요일도 모자란 것이다', () => {
  const p = plan([{ agents: ['PBV-01', 'PBV-02'], days: ['mon', 'tue', 'wed', 'thu'], from: '07:00', to: '10:00' }]);
  assert.deepEqual(p.gaps.map((g) => [g.days, g.from, g.to, g.need, g.have]), [
    [['mon', 'tue', 'wed', 'thu'], 390, 405, 2, 0],
    [['fri'], 390, 585, 2, 0],
  ]);
});

test('정원이나 ODD가 맞지 않는 차량은 세지 않는다', () => {
  // PBV-03은 비 오는 날 운행할 수 없다
  const p = plan([{ agents: ['PBV-01', 'PBV-03'], from: '06:30', to: '10:00' }]);
  assert.equal(p.pool, 2);
  assert.equal(p.gaps[0].have, 1);
});

test('기간이 다른 할당 파일은 기간마다 따로 본다', () => {
  const one = [{ agents: ['PBV-01'] }];
  const two = [{ agents: ['PBV-02'] }];
  assert.deepEqual(plan(one, { more: [[two, ['2027-03-01', '2027-03-31']]] }).gaps, []);
  assert.equal(plan(one, { more: [[two, ['2027-04-01', '2027-04-30']]] }).gaps.length, 1);
  assert.equal(plan(one, { today: '2027-04-01' }).planned, false);
});

test('아직 정하지 않은 것이 있으면 계산하지 않는다', () => {
  assert.equal(plan([], { headway: undefined, hours: [] }), null);
  assert.equal(plan([], { headway: null }), null);
});
