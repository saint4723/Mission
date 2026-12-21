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
    odd: 'road-zone',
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

export function newService(taken, type) {
  const base = {
    apiVersion: API,
    kind: 'ServiceConfig',
    metadata: { id: unique(type === 'drt' ? 'drt-new' : 'robot-new', taken), title: type === 'drt' ? '새 DRT 서비스' : '새 배송로봇 서비스' },
    serviceType: type,
    hours: [{ days: ['mon', 'tue', 'wed', 'thu', 'fri'], from: '09:00', to: '18:00' }],
    area: [],
    odd: type === 'drt' ? 'road-zone' : 'sidewalk-zone',
  };
  if (type === 'drt') base.drt = { pickupMode: 'virtualStops', virtualStops: [], maxWaitMin: 15, maxDetourMin: 10, advanceBookingMin: 0, maxPartySize: 4, template: 'drt-trip' };
  else base.robotDelivery = { hubs: [], maxWeightKg: 20, sizes: ['S', 'M'], temperatures: ['ambient'], handoverMethods: ['pin', 'qr'], handoverWaitMin: 10, template: 'robot-parcel-delivery' };
  return base;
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
  pbv: ['navigate.road', 'passenger.board', 'passenger.carry', 'cargo.carry', 'charge.dock'],
  robot: ['navigate.sidewalk', 'cargo.carry', 'cargo.lock', 'cargo.unload', 'elevator.ride', 'charge.dock'],
};
