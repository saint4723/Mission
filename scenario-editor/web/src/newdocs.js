// 새 문서의 기본 모양
const API = 'mission.platform/v1alpha1';
const pad = (n) => String(n).padStart(2, '0');
function kstNow() {
  const d = new Date(Date.now() + 9 * 3600 * 1000);
  return { y: d.getUTCFullYear(), m: pad(d.getUTCMonth() + 1), d: pad(d.getUTCDate()), hh: pad(d.getUTCHours()), mm: pad(d.getUTCMinutes()) };
}
export const stamp = () => {
  const t = kstNow();
  return `${t.y}${t.m}${t.d}`;
};
export const todayIso = () => {
  const t = kstNow();
  return `${t.y}-${t.m}-${t.d}`;
};
export const nowIso = () => {
  const t = kstNow();
  return `${t.y}-${t.m}-${t.d}T${t.hh}:${t.mm}:00+09:00`;
};
const unique = (base, taken) => {
  let id = base;
  for (let n = 2; taken.has(id); n++) id = `${base}-${n}`;
  return id;
};

export function newRoute(taken) {
  return {
    apiVersion: API,
    kind: 'Route',
    metadata: { id: unique('route-new', taken), version: '0.1.0', title: '새 노선' },
    odd: '', // 정류장을 찍으면 노선 편집 화면이 지나는 ODD 구역을 찾아 넣는다
    shape: 'round-trip',
    defaultDwellSec: 30,
    stops: [],
  };
}

export function newPbvPlan(taken, tplVersion, routeId, depot) {
  return {
    apiVersion: API,
    kind: 'MissionSpec',
    metadata: { id: unique(`PBV-${stamp()}-01`, taken), requestedBy: { role: 'operator', id: 'service-editor' }, createdAt: nowIso() },
    template: { name: 'pbv-fixed-route', version: tplVersion || '0.3.0' },
    params: {
      route: routeId || '',
      tripCount: 8,
      vehicleCount: 2,
      firstDepartureTime: `${todayIso()}T07:00:00+09:00`,
      headwayMin: 15,
      ...(depot ? { depot } : {}),
      minPassengerCapacity: 8,
      minBatteryPct: 60,
    },
    priority: 5,
  };
}

export function newFleet(taken) {
  return { apiVersion: API, kind: 'Fleet', metadata: { id: unique('fleet-new', taken), title: '새 차량 등록' }, sites: [], agents: [] };
}

// 차고지(depot)·로봇 거점(robotBase). taken: 모든 차량 파일의 거점 id
export function newSite(kind, taken, location) {
  const [prefix, word] = kind === 'depot' ? ['depot', '차고지'] : ['base', '로봇 거점'];
  let n = 1;
  while (taken.has(`${prefix}-${pad(n)}`)) n++;
  return { id: `${prefix}-${pad(n)}`, name: `${word} ${n}`, kind, location };
}

const SERVICE_BASE = {
  'pbv-route': { id: 'pbv-new', title: '새 PBV 노선 서비스', odd: { zones: ['road-zone'], timeOfDay: ['day'], weather: ['clear'] } },
  drt: { id: 'drt-new', title: '새 호출형 서비스', odd: { zones: ['road-zone'], timeOfDay: ['day'], weather: ['clear'] } },
  'robot-delivery': { id: 'robot-new', title: '새 배송로봇 서비스', odd: { zones: ['sidewalk-zone'], timeOfDay: ['day'], weather: ['clear'] } },
  'pbv-delivery': { id: 'pbv-cargo-new', title: '새 PBV 화물 서비스', odd: { zones: ['road-zone'], timeOfDay: ['day'], weather: ['clear'] } },
  'relay-delivery': { id: 'relay-new', title: '새 연계 배송 서비스', odd: { zones: [] } }, // 구역은 고른 중계거점에 맞춰 화면이 제안한다
};

// zones: 있는 ODD 구역 id 목록 (기본값 중 없는 구역은 뺀다)
export function newService(taken, type, { routeId, zones } = {}) {
  const b = SERVICE_BASE[type];
  const odd = structuredClone(b.odd);
  if (zones) odd.zones = odd.zones.filter((z) => zones.has(z));
  const base = {
    apiVersion: API,
    kind: 'ServiceConfig',
    metadata: { id: unique(b.id, taken), title: b.title },
    serviceType: type,
    hours: [{ days: ['mon', 'tue', 'wed', 'thu', 'fri'], from: type === 'pbv-route' ? '07:00' : '09:00', to: type === 'pbv-route' ? '09:00' : '18:00' }],
  };
  if (type !== 'pbv-route') base.area = [];
  if (odd.zones.length) base.odd = odd;
  if (type === 'pbv-route') base.pbvRoute = { route: routeId || '', headwayMin: 15, minPassengerCapacity: 8, minBatteryPct: 60 };
  else if (type === 'drt') base.drt = { maxWaitMin: 15, boardingWaitMin: 5, advanceBookingMin: 0, maxPartySize: 4 };
  else if (type === 'pbv-delivery') base.pbvDelivery = { maxWeightKg: 20, sizes: ['S', 'M'], temperatures: ['ambient'], handoverMethods: ['pin', 'qr'], handoverWaitMin: 10 };
  else if (type === 'relay-delivery') base.relayDelivery = { relayHubs: [], transferMethods: ['staffManual'], maxWeightKg: 20, sizes: ['S', 'M'], temperatures: ['ambient'], handoverMethods: ['pin', 'qr'], handoverWaitMin: 10 };
  else base.robotDelivery = { hubs: [], maxWeightKg: 20, sizes: ['S', 'M'], temperatures: ['ambient'], handoverMethods: ['pin', 'qr'], handoverWaitMin: 10 };
  return base;
}

export function newOddSet(taken) {
  return { apiVersion: API, kind: 'OddZoneSet', metadata: { id: unique('odd-new', taken), title: '새 ODD 구역 정의' }, zones: [] };
}

// 스키마가 항목을 하나 이상 요구하므로 첫 항목과 함께 만든다
export function newRelayHubSet(taken, hub) {
  return { apiVersion: API, kind: 'RelayHubSet', metadata: { id: unique('relay-hubs', taken), version: '0.1.0', title: '중계거점' }, hubs: [hub] };
}

export function newLockerSet(taken, locker) {
  return { apiVersion: API, kind: 'LockerSet', metadata: { id: unique('lockers', taken), version: '0.1.0', title: '무인보관함' }, lockers: [locker] };
}

export function newInfraSet(taken, unit) {
  return { apiVersion: API, kind: 'InfraSet', metadata: { id: unique('infra', taken), version: '0.1.0', title: '이동형 인프라' }, units: [unit] };
}

export function newAssignment(taken) {
  const t = kstNow();
  const last = new Date(Date.UTC(t.y, Number(t.m), 0)).getUTCDate();
  return {
    apiVersion: API,
    kind: 'Assignment',
    metadata: { id: unique(`assign-${t.y}-${t.m}`, taken), title: `${t.y}년 ${Number(t.m)}월 할당` },
    validFrom: `${t.y}-${t.m}-01`,
    validTo: `${t.y}-${t.m}-${pad(last)}`,
    entries: [],
  };
}

// taken: 모든 차량 파일의 id. 한 파일만 보면 파일마다 같은 번호가 생긴다
export function newAgent(type, taken, home) {
  const prefix = type === 'pbv' ? 'PBV' : 'DR';
  let n = 1;
  while (taken.has(`${prefix}-${pad(n)}`)) n++;
  const a = { id: `${prefix}-${pad(n)}`, type, name: `${type === 'pbv' ? 'PBV' : '배송로봇'} ${n}호` };
  if (type === 'pbv') Object.assign(a, { capabilities: ['navigate.road', 'passenger.board', 'passenger.carry'], passengerCapacity: 12 });
  else Object.assign(a, { capabilities: ['navigate.sidewalk', 'cargo.carry', 'cargo.lock', 'cargo.unload'], cargo: { maxWeightKg: 20, sizes: ['S', 'M'] } });
  if (home) a.home = home;
  return a;
}

export const CAPABILITIES = {
  pbv: ['navigate.road', 'passenger.board', 'passenger.carry', 'passenger.wheelchair', 'cargo.carry', 'cargo.lock', 'cargo.unload', 'cargo.transfer', 'robot.carry', 'charge.dock'],
  robot: ['navigate.sidewalk', 'cargo.carry', 'cargo.lock', 'cargo.unload', 'cargo.transfer', 'transit.board', 'elevator.ride', 'charge.dock'],
};

// 서술로 만든 1회성 운행 계획(MissionSpec, pbv-fixed-route)을 반복 운행하는 PBV 노선 서비스로 바꾼다.
// 첫 출발 날짜가 평일이면 평일, 주말이면 주말에 같은 시간표로 운행한다. 차고지 좌표는 서비스에 옮기지 않는다.
export function planToService(spec, taken, routeDoc, zones) {
  const p = spec.params || {};
  const t = String(p.firstDepartureTime || '');
  const from = /T(\d{2}:\d{2})/.exec(t)?.[1] || '07:00';
  const date = /^(\d{4})-(\d{2})-(\d{2})/.exec(t);
  const dow = date ? new Date(Date.UTC(+date[1], +date[2] - 1, +date[3])).getUTCDay() : 1;
  const headway = Number.isInteger(p.headwayMin) && p.headwayMin > 0 ? p.headwayMin : 15;
  const trips = Number.isInteger(p.tripCount) && p.tripCount > 1 ? p.tripCount : 2;
  const [h, m] = from.split(':').map(Number);
  const end = Math.min(h * 60 + m + (trips - 1) * headway, 23 * 60 + 55);
  const svc = newService(taken, 'pbv-route', { routeId: p.route, zones });
  svc.metadata.title = `${routeDoc?.metadata?.title || p.route || 'PBV'} 노선 서비스`;
  svc.hours = [{ days: dow === 0 || dow === 6 ? ['sat', 'sun'] : ['mon', 'tue', 'wed', 'thu', 'fri'], from, to: `${pad(Math.floor(end / 60))}:${pad(end % 60)}` }];
  svc.pbvRoute.headwayMin = headway;
  if (Number.isInteger(p.minPassengerCapacity)) svc.pbvRoute.minPassengerCapacity = p.minPassengerCapacity;
  if (Number.isInteger(p.minBatteryPct)) svc.pbvRoute.minBatteryPct = p.minBatteryPct;
  if (routeDoc?.odd && zones?.has(routeDoc.odd)) (svc.odd ||= { zones: [] }).zones = [...new Set([...svc.odd.zones, routeDoc.odd])];
  return { svc, vehicleCount: p.vehicleCount };
}
