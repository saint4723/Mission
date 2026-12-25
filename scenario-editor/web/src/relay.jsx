// 중계거점(RelayHubSet), 무인보관함(LockerSet), 이동형 인프라(InfraSet) 편집.
// 거점과 보관함은 서로 이어지므로 모든 파일의 항목을 한 지도에 함께 보여 주고, 고친 내용은 그 항목이 든 파일에 쓴다.
import { useState } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Select, Chips, Time, issuesAt, setOrDelete } from './form.jsx';
import { edit, addDoc, notify, frameFor, mapIdOf, context, state } from './store.js';
import { MapOrigin } from './common.jsx';
import { newInfraSet, newLockerSet, newRelayHubSet } from './newdocs.js';
import { zoneAt } from './oddmatch.js';
import { titleOf } from './kinds.js';
import { METHOD_LABEL, unreadRelayFiles } from './rules.js';
import { siteFileOf, distanceText } from './sites.jsx';
import { basesNear, shiftBases } from './follow.js';
import { OldRelayFiles } from './oldrelay.jsx';

const KINDS = {
  hub: { kind: 'RelayHubSet', list: 'hubs', word: '중계거점', prefix: 'HUB', make: newRelayHubSet },
  locker: { kind: 'LockerSet', list: 'lockers', word: '무인보관함', prefix: 'LK', make: newLockerSet },
  infra: { kind: 'InfraSet', list: 'units', word: '이동형 인프라', prefix: 'IF', make: newInfraSet },
};
const SIZES = ['S', 'M', 'L'];
const TEMPS = [
  ['ambient', '상온'],
  ['chilled', '냉장'],
  ['frozen', '냉동'],
];
const MODES = [
  ['solutionLed', '플랫폼이 칸을 열고 닫음'],
  ['robotLed', '로봇이 스스로 처리'],
];
const STAFFED = ['staffManual', 'lockerVia'];
const deg = (r) => Math.round((r * 180) / Math.PI);
const rad = (d) => Math.round(((d * Math.PI) / 180) * 100) / 100;

// 모든 파일의 항목을 { type, file, i, item }으로 편다
const itemsOf = (type) => {
  const unread = unreadRelayFiles(state.files); // 플랫폼이 읽지 않는 파일은 고쳐도 소용없어 보이지 않는다
  return state.files
    .filter((f) => !unread.has(f) && f.doc?.kind === KINDS[type].kind && !f.errors.length)
    .flatMap((file) => (Array.isArray(file.doc[KINDS[type].list]) ? file.doc[KINDS[type].list] : []).map((item, i) => ({ type, file, i, item })).filter((x) => x.item && typeof x.item === 'object'));
};

const latLngOf = (loc) => frameFor(loc?.mapId || 'demo-map').latLngOf(loc);
const asLatLon = (loc) => {
  if (!loc) return null;
  const [lat, lon] = latLngOf(loc);
  return { lat, lon };
};
// 위경도로 위치를 옮긴다. 지도와 방향(theta)은 그대로 둔다
const moved = (loc, lat, lon) => ({ ...frameFor(loc.mapId).location(lat, lon), ...('theta' in loc ? { theta: loc.theta } : {}) });
const metersBetween = (a, b) => {
  const [p, q] = [latLngOf(a), latLngOf(b)];
  return Math.round(Math.hypot((p[0] - q[0]) * 111320, (p[1] - q[1]) * 111320 * Math.cos((p[0] * Math.PI) / 180)));
};
const zoneList = () => [...context().registry.zones.values()];

// 이 항목을 가리키는 곳. 중계거점은 연계 서비스와 주문, 무인보관함은 배송로봇 서비스와 중계거점과 주문
function usersOf(type, id) {
  const out = [];
  for (const { doc } of state.files) {
    if (type === 'hub' && doc?.kind === 'ServiceConfig' && doc.relayDelivery?.relayHubs?.includes(id)) out.push(doc.metadata?.title || doc.metadata?.id);
    if (type === 'locker' && doc?.kind === 'ServiceConfig' && doc.robotDelivery?.lockers?.includes(id)) out.push(doc.metadata?.title || doc.metadata?.id);
    if (type === 'locker' && doc?.kind === 'RelayHubSet') for (const h of doc.hubs || []) if (h?.lockers?.includes(id)) out.push(h.name || h.id);
    if (doc?.kind === 'MissionSpec' && Object.values(doc.params || {}).includes(id)) out.push(`주문 ${doc.metadata?.id}`);
  }
  return out;
}

function renameItem({ type, file, i, item }, id) {
  const old = item.id;
  if (!id || itemsOf(type).some((x) => x.item !== item && x.item.id === id)) return notify(id ? `이미 있는 id입니다: ${id}` : 'id를 비울 수 없습니다', 'error');
  edit((d) => (d[KINDS[type].list][i].id = id), file.path);
  const swap = (list) => list.map((x) => (x === old ? id : x));
  for (const f of state.files) {
    const d = f.doc;
    if (type === 'hub' && d?.kind === 'ServiceConfig' && d.relayDelivery?.relayHubs?.includes(old)) edit((x) => (x.relayDelivery.relayHubs = swap(x.relayDelivery.relayHubs)), f.path);
    if (type === 'locker' && d?.kind === 'ServiceConfig' && d.robotDelivery?.lockers?.includes(old)) edit((x) => (x.robotDelivery.lockers = swap(x.robotDelivery.lockers)), f.path);
    if (type === 'locker' && d?.kind === 'RelayHubSet' && (d.hubs || []).some((h) => h?.lockers?.includes(old))) edit((x) => x.hubs.forEach((h) => h.lockers && (h.lockers = swap(h.lockers))), f.path);
    if (d?.kind === 'MissionSpec' && Object.values(d.params || {}).includes(old)) edit((x) => Object.keys(x.params).forEach((k) => x.params[k] === old && (x.params[k] = id)), f.path);
  }
}

export function RelayEditor({ onOpenSite }) {
  const [follow, setFollow] = useState(null); // 옮긴 중계거점: { id, from 처음 위치, bases 그 옆에 있던 로봇 거점 id }
  const [sel, setSel] = useState(null); // { type, id }
  const [adding, setAdding] = useState(null); // { type, hub? } hub는 새 보관함을 이을 중계거점 id
  const [focus, setFocus] = useState(null);
  const [target, setTarget] = useState({}); // 새 항목을 넣을 파일: { hub: path, locker: path }
  const hubs = itemsOf('hub');
  const lockers = itemsOf('locker');
  const units = itemsOf('infra');
  const all = [...hubs, ...lockers, ...units];
  const cur = sel && all.find((x) => x.type === sel.type && x.item.id === sel.id);
  const mapId = mapIdOf(all.map((x) => x.item));
  const frame = frameFor(mapId);
  const zones = context().registry.zones;

  const pick = (x, zoom) => {
    setSel({ type: x.type, id: x.item.id });
    setAdding(null);
    if (zoom && x.item.location) setFocus({ key: Date.now(), loc: asLatLon(x.item.location) });
  };

  const addAt = (lat, lon) => {
    if (!adding) return;
    const { type, hub } = adding;
    const k = KINDS[type];
    const ids = new Set(itemsOf(type).map((x) => x.item.id));
    let n = 1;
    while (ids.has(`${k.prefix}${String(n).padStart(2, '0')}`)) n++;
    const id = `${k.prefix}${String(n).padStart(2, '0')}`;
    const location = frame.location(lat, lon);
    const walk = zoneAt(location, zoneList(), 'walk')?.id;
    const item =
      type === 'infra'
        ? { id, name: `새 이동형 인프라 ${n}`, location }
        : type === 'hub'
        ? { id, name: `새 중계거점 ${n}`, location, roadZone: zoneAt(location, zoneList(), 'road')?.id || '', sidewalkZone: walk || '', methods: ['robotBoarding'], capacity: 1 }
        : // 로봇은 보관함 남쪽 4 m에 서서 북쪽(보관함)을 본다. 실제 위치는 지도에서 옮긴다
          { id, name: `새 무인보관함 ${n}`, location, stopPoint: { ...frame.location(lat - 4 / 111320, lon), theta: 1.57 }, handoverModes: ['solutionLed'], compartments: [{ size: 'S', count: 4 }, { size: 'M', count: 4 }], ...(walk ? { zone: walk } : {}) };
    const unread = unreadRelayFiles(state.files);
    const files = state.files.filter((f) => f.doc?.kind === k.kind && !f.errors.length && !unread.has(f));
    const file = files.find((f) => f.path === target[type]) || files[0];
    if (file) edit((d) => (d[k.list] ||= []).push(item), file.path);
    else {
      const keep = state.active;
      addDoc(k.make(new Set(state.files.filter((f) => f.doc?.kind === k.kind).map((f) => f.doc.metadata?.id)), item), `# ${k.word} 목록 (서비스 에디터에서 만듦)`);
      state.active = keep;
    }
    const at = hub && itemsOf('hub').find((x) => x.item.id === hub);
    if (at) edit((d) => (d.hubs[at.i].lockers = [...(d.hubs[at.i].lockers || []), id]), at.file.path);
    setSel(at ? { type: 'hub', id: hub } : { type, id });
    setAdding(null);
  };

  const remove = (x) => {
    const k = KINDS[x.type];
    const users = usersOf(x.type, x.item.id);
    if (users.length) return notify(`‘${x.item.name}’을 쓰는 곳이 있어 지우지 않았습니다. 먼저 빼세요: ${users.join(', ')}`, 'error');
    if (x.file.doc[k.list].length === 1) return notify(`파일에는 ${k.word}이 하나 이상 있어야 합니다. 쓰지 않으려면 ‘사용’을 끄세요.`, 'error');
    edit((d) => d[k.list].splice(x.i, 1), x.file.path);
    setSel(null);
  };

  const isSel = (x) => cur?.item === x.item;
  const points = [
    ...hubs.map((x) => ({ key: `hub|${x.item.id}|location`, loc: asLatLon(x.item.location), label: String(x.item.name || x.item.id).replace(/\s*\(.*\)$/, ''), kind: x.item.enabled === false ? 'off' : 'hub', draggable: true, selected: isSel(x), title: `중계거점 ${x.item.id} · ${x.item.name}` })),
    ...lockers.map((x) => ({ key: `locker|${x.item.id}|location`, loc: asLatLon(x.item.location), label: x.item.id, kind: x.item.enabled === false ? 'off' : 'locker', draggable: true, selected: isSel(x), title: `무인보관함 ${x.item.id} · ${x.item.name}` })),
    ...(cur?.type === 'locker' && cur.item.stopPoint ? [{ key: `locker|${cur.item.id}|stopPoint`, loc: asLatLon(cur.item.stopPoint), label: '▲ 로봇', kind: 'robotstop', draggable: true, title: '배송로봇이 서는 지점' }] : []),
    ...units.map((x) => ({ key: `infra|${x.item.id}|location`, loc: asLatLon(x.item.location), label: x.item.id, kind: x.item.enabled === false ? 'off' : 'infra', draggable: true, selected: isSel(x), title: `이동형 인프라 ${x.item.id} · ${x.item.name}` })),
  ];
  const lines = hubs.flatMap((x) => (x.item.lockers || []).map((id) => lockers.find((l) => l.item.id === id)).filter((l) => l?.item.location && x.item.location).map((l) => ({ locs: [asLatLon(x.item.location), asLatLon(l.item.location)], color: '#7c3aed', dash: '4 5', weight: 2 })));
  const curZones = cur ? [cur.item.roadZone, cur.item.sidewalkZone, cur.item.zone].map((z) => zones.get(z)).filter(Boolean) : [];
  const drag = (key, lat, lon) => {
    const [type, id, field] = key.split('|');
    const x = all.find((y) => y.type === type && y.item.id === id);
    if (!x) return;
    const to = moved(x.item[field], lat, lon);
    if (type === 'hub') moveHub(x, to);
    else edit((d) => (d[KINDS[type].list][x.i][field] = to), x.file.path);
  };
  // 중계거점을 옮기고, 옆에 있던 로봇 거점도 옮길지 묻는다. 답하기 전에 또 옮기면 처음 위치부터의 거리로 센다
  const moveHub = (x, to) => {
    if (follow?.id !== x.item.id) {
      const bases = basesNear(x.item.location).map((s) => s.id);
      setFollow(bases.length ? { id: x.item.id, from: structuredClone(x.item.location), bases } : null);
    }
    edit((d) => (d.hubs[x.i].location = to), x.file.path);
  };
  const followHub = follow && hubs.find((x) => x.item.id === follow.id);
  const followBases = followHub ? follow.bases.map((id) => context().registry.sites.get(id)).filter(Boolean) : [];
  const followNow = () => {
    const paths = shiftBases(follow.bases, follow.from, followHub.item.location);
    setFollow(null);
    notify(`${followBases.map((s) => s.name || s.id).join(', ')}도 옮겼습니다. ‘저장’을 눌러야 ${paths.join(', ')}에 반영됩니다.`, 'ok');
  };

  return (
    <div class="editor two-col">
      <div class="col-map">
        <div class="toolbar">
          <span>추가:</span>
          <div class="seg">
            {Object.entries(KINDS).map(([type, k]) => (
              <button class={adding?.type === type ? 'on' : ''} onClick={() => setAdding(adding?.type === type ? null : { type })}>
                {k.word}
              </button>
            ))}
          </div>
          <span class="muted">
            중계거점 {hubs.length}곳 · 무인보관함 {lockers.length}곳 · 이동형 인프라 {units.length}대
          </span>
        </div>
        <OldRelayFiles />
        {followBases.length > 0 && (
          <div class="merge-box" role="status">
            <span>
              ‘{followHub.item.name || follow.id}’을 옮겼습니다. 옆에 있던 {followBases.map((s) => `‘${s.name || s.id}’`).join(', ')}도 같은 거리만큼 옮길까요?
            </span>
            <button class="small accent" onClick={followNow}>
              함께 옮기기
            </button>
            <button class="small" onClick={() => setFollow(null)}>
              로봇 거점은 그대로 두기
            </button>
          </div>
        )}
        <MapView
          frame={frame}
          fitKey="relay"
          focus={focus}
          placing={!!adding}
          points={points}
          lines={lines}
          polygons={curZones.map((z) => ({ locs: (z.area || []).map(asLatLon), color: '#64748b', text: `ODD 구역: ${z.name}` }))}
          onMapClick={addAt}
          onPointClick={(key) => {
            const [type, id] = key.split('|');
            const x = all.find((y) => y.type === type && y.item.id === id);
            if (x) pick(x);
          }}
          onPointDrag={drag}
          hint={adding ? `지도를 눌러 ${adding.hub ? `‘${adding.hub}’에 이을 ` : ''}${KINDS[adding.type].word} 위치 지정` : '끌어서 위치를 옮깁니다'}
        />
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        {cur ? (
          <>
            <button class="link" onClick={() => setSel(null)}>
              ← 목록으로
            </button>
            {cur.type === 'hub' ? (
              <HubForm x={cur} lockers={lockers} onOpen={(l) => pick(l, true)} onAddLocker={() => (setAdding({ type: 'locker', hub: cur.item.id }), setFocus({ key: Date.now(), loc: asLatLon(cur.item.location) }))} placing={!!adding?.hub} onRename={setSel} onMove={(to) => moveHub(cur, to)} onOpenSite={onOpenSite} />
            ) : cur.type === 'infra' ? (
              <InfraForm x={cur} onRename={setSel} />
            ) : (
              <LockerForm x={cur} onRename={setSel} />
            )}
            <div class="btn-row gap-top">
              <button class="danger" onClick={() => remove(cur)}>
                {KINDS[cur.type].word} 삭제
              </button>
            </div>
          </>
        ) : (
          <>
            <List type="hub" items={hubs} onPick={(x) => pick(x, true)} target={target} setTarget={setTarget} note="배송로봇과 PBV가 화물을 넘기는 곳입니다. 연계 서비스에서 이 가운데 골라 씁니다." />
            <List type="locker" items={lockers} onPick={(x) => pick(x, true)} target={target} setTarget={setTarget} note="배송로봇과 고객이 물품을 넣고 꺼내는 보관함입니다. 고객에게 열려면 배송로봇 서비스의 첫 단계에서 고르고, 연계 배송에 쓰려면 중계거점에 이으세요." />
            <List type="infra" items={units} onPick={(x) => pick(x, true)} target={target} setTarget={setTarget} note="구역의 교통 정보를 모으는 장치입니다. 장애가 나면 서비스 관제에서 다시 켜거나 현장요원을 보냅니다." />
          </>
        )}
      </div>
    </div>
  );
}

function List({ type, items, onPick, note, target, setTarget }) {
  const k = KINDS[type];
  const unread = unreadRelayFiles(state.files);
  const files = state.files.filter((f) => f.doc?.kind === k.kind && !unread.has(f));
  const usable = files.filter((f) => !f.errors.length);
  return (
    <section>
      <h3>{k.word}</h3>
      <p class="muted small">{note}</p>
      {files.flatMap((f) => (f.errors.length ? [`${f.path}: YAML을 읽지 못했습니다. ‘파일’ 메뉴에서 고치세요.`] : f.issues.filter((i) => i.path.length < 2).map((i) => `${f.path}: ${i.msg}`))).map((m) => (
        <div class="err">{m}</div>
      ))}
      <div class="vehicles">
        {items.map((x) => {
          const bad = issuesAt(x.file.issues, k.list, x.i);
          const users = usersOf(type, x.item.id);
          return (
            <button class="vehicle" onClick={() => onPick(x)}>
              <span class="v-main">
                <b>
                  {x.item.id} · {x.item.name}
                </b>
                <span class="muted small">
                  {type === 'infra' ? null : type === 'hub' ? (x.item.methods || []).filter((m) => METHOD_LABEL[m]).map((m) => METHOD_LABEL[m]).join(', ') : (x.item.compartments || []).map((c) => `${c.size} ${c.count}칸`).join(', ')}
                  {type !== 'infra' && ` · 쓰는 곳 ${users.length}`}
                </span>
                {x.item.enabled === false && <span class="v-warn">사용하지 않음</span>}
                {bad.length > 0 && <span class="v-warn">확인 필요 {bad.length}건</span>}
              </span>
            </button>
          );
        })}
      </div>
      {!items.length && <p class="muted">아직 없습니다. 위의 ‘추가’에서 {k.word}을 누르고 지도에 위치를 찍으세요.</p>}
      {usable.length > 1 && (
        <Field label={`새 ${k.word}을 넣을 파일`}>
          <Select value={target[type] || usable[0].path} options={usable.map((f) => [f.path, `${titleOf(f.doc, f.path)} (${f.path})`])} onChange={(v) => setTarget({ ...target, [type]: v })} />
        </Field>
      )}
    </section>
  );
}

function HubForm({ x, lockers, onOpen, onAddLocker, placing, onRename, onMove, onOpenSite }) {
  const h = x.item;
  const set = (fn) => edit((d) => fn(d.hubs[x.i]), x.file.path);
  const at = (...p) => issuesAt(x.file.issues, 'hubs', x.i, ...p);
  const methods = (h.methods || []).filter((m) => METHOD_LABEL[m]); // 예전 파일의 직접 환적은 고칠 때 빠진다
  const users = usersOf('hub', h.id);
  const setMethods = (v) =>
    set((d) => {
      d.methods = v;
      if (v.some((m) => STAFFED.includes(m)) && !d.staffHours) d.staffHours = ['09:00-18:00'];
    });
  const stops = new Map();
  for (const r of context().registry.routes.values()) for (const s of [...(r.stops || []), ...(r.returnStops || [])]) if (s?.id && !stops.has(s.id)) stops.set(s.id, `${s.id} · ${s.name || ''} (${r.metadata?.title || r.metadata?.id})`);
  const near = [...lockers].filter((l) => l.item.location && h.location).map((l) => ({ ...l, m: metersBetween(h.location, l.item.location) })).sort((a, b) => a.m - b.m);
  const linked = h.lockers || [];
  return (
    <>
      <section>
        <h3>{h.name}</h3>
        <ItemIssues issues={at()} shown={['stop', 'methods', 'staffHours', 'operatingHours', 'lockers', 'id']} />
        <div class="grid">
          <Common x={x} set={set} at={at} onRename={onRename} />
          <PositionFields label="PBV가 서는 위치" loc={h.location} onChange={onMove} />
          <NearestBase loc={h.location} onOpenSite={onOpenSite} />
          <ZoneField label="PBV가 들어오는 차도 구역" value={h.roadZone} loc={h.location} kind="road" onChange={(v) => set((d) => (d.roadZone = v))} />
          <ZoneField label="로봇이 들어오는 보도 구역" value={h.sidewalkZone} loc={h.location} kind="walk" onChange={(v) => set((d) => (d.sidewalkZone = v))} />
        </div>
      </section>
      <section>
        <h3>환적 방식</h3>
        <Field label="이 거점에서 쓸 수 있는 방식" wide issues={at('methods')}>
          <Chips value={methods} options={Object.entries(METHOD_LABEL)} onChange={setMethods} />
        </Field>
        {(methods.some((m) => STAFFED.includes(m)) || h.staffHours) && <Ranges label="현장요원 근무 시간" value={h.staffHours} issues={at('staffHours')} onChange={(v) => set((d) => setOrDelete(d, 'staffHours', v))} />}
        {(methods.includes('lockerVia') || linked.length > 0) && (
          <div class="field gap-top">
            <span class="lbl">이 거점에 이은 무인보관함</span>
            <div class="vehicles">
              {near.map((l) => {
                const on = linked.includes(l.item.id);
                return (
                  <div class="btn-row">
                    <label class="check">
                      <input type="checkbox" checked={on} onChange={() => set((d) => setOrDelete(d, 'lockers', on ? linked.filter((i) => i !== l.item.id) : [...linked, l.item.id]))} />
                      {l.item.id} · {l.item.name} <span class="muted small">{l.m >= 1000 ? `${(l.m / 1000).toFixed(1)}km` : `${l.m}m`}</span>
                    </label>
                    <button class="small" onClick={() => onOpen(l)}>
                      고치기
                    </button>
                  </div>
                );
              })}
            </div>
            {at('lockers').map((i) => (
              <div class="err">{i.msg}</div>
            ))}
            {methods.includes('lockerVia') && !linked.length && <p class="v-warn">무인보관함 경유를 쓰려면 보관함을 하나 이상 이어야 합니다.</p>}
            {placing ? <div class="draw-box">왼쪽 지도에서 새 무인보관함 위치를 누르세요</div> : <div><button onClick={onAddLocker}>+ 새 무인보관함을 만들어 잇기</button></div>}
          </div>
        )}
      </section>
      <section>
        <h3>운영 조건</h3>
        <div class="grid">
          <Field label="동시에 할 수 있는 환적 수" hint="PBV가 설 수 있는 자리 수. 비우면 1">
            <Num integer min={1} allowEmpty value={h.capacity} onChange={(v) => set((d) => setOrDelete(d, 'capacity', v))} />
          </Field>
          <Field label="옮길 수 있는 가장 큰 화물">
            <Select value={h.maxParcelSize} options={SIZES} placeholder="제한 없음" onChange={(v) => set((d) => setOrDelete(d, 'maxParcelSize', v))} />
          </Field>
          <Field label="겹치는 노선 정류장" issues={at('stop')}>
            <Select value={h.stop} options={[...stops]} placeholder="없음" onChange={(v) => set((d) => setOrDelete(d, 'stop', v))} />
          </Field>
          <Check label="현장요원이 화물을 맡아 둘 수 있음" on={!!h.storage} onChange={(v) => set((d) => (d.storage = v))} />
        </div>
        <Ranges label="거점 운영 시간" hint="비우면 항상 쓸 수 있습니다" value={h.operatingHours} issues={at('operatingHours')} onChange={(v) => set((d) => setOrDelete(d, 'operatingHours', v))} />
        <UsedBy users={users} />
      </section>
    </>
  );
}

function LockerForm({ x, onRename }) {
  const l = x.item;
  const set = (fn) => edit((d) => fn(d.lockers[x.i]), x.file.path);
  const at = (...p) => issuesAt(x.file.issues, 'lockers', x.i, ...p);
  return (
    <>
      <section>
        <h3>{l.name}</h3>
        <ItemIssues issues={at()} shown={['handoverModes', 'compartments', 'operatingHours', 'id']} />
        <div class="grid">
          <Common x={x} set={set} at={at} onRename={onRename} />
          <PositionFields label="보관함 위치" loc={l.location} onChange={(v) => set((d) => (d.location = v))} />
          <PositionFields label="로봇이 서는 지점" loc={l.stopPoint} onChange={(v) => set((d) => (d.stopPoint = v))} />
          <Field label="로봇이 바라보는 방향(도)" hint="동쪽 0, 북쪽 90, 서쪽 180, 남쪽 -90">
            <Num integer min={-180} max={360} allowEmpty value={typeof l.stopPoint?.theta === 'number' ? deg(l.stopPoint.theta) : undefined} onChange={(v) => set((d) => setOrDelete(d.stopPoint, 'theta', v === undefined ? undefined : rad(v)))} />
          </Field>
          <ZoneField label="로봇이 들어오는 보도 구역" value={l.zone} loc={l.location} kind="walk" optional onChange={(v) => set((d) => setOrDelete(d, 'zone', v))} />
        </div>
      </section>
      <section>
        <h3>칸</h3>
        <table class="tbl">
          <thead>
            <tr>
              <th>크기</th>
              <th>개수</th>
              <th>온도</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {(l.compartments || []).map((c, i) => (
              <tr>
                <td>
                  <Select value={c.size} options={SIZES} onChange={(v) => set((d) => (d.compartments[i].size = v))} />
                </td>
                <td>
                  <Num integer min={1} value={c.count} onChange={(v) => set((d) => (d.compartments[i].count = v))} />
                </td>
                <td>
                  <Select value={c.temperature || 'ambient'} options={TEMPS} onChange={(v) => set((d) => setOrDelete(d.compartments[i], 'temperature', v === 'ambient' ? undefined : v))} />
                </td>
                <td class="row-btns">
                  <button class="icon danger" aria-label="이 칸 종류 삭제" onClick={() => set((d) => d.compartments.splice(i, 1))}>
                    ✕
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {at('compartments').map((i) => (
          <div class="err">{i.msg}</div>
        ))}
        <button class="small" onClick={() => set((d) => (d.compartments ||= []).push({ size: 'M', count: 1 }))}>
          + 칸 종류 추가
        </button>
        <div class="gap-top">
          <Field label="로봇과 화물을 주고받는 방식" wide issues={at('handoverModes')}>
            <Chips value={l.handoverModes || []} options={MODES} onChange={(v) => set((d) => (d.handoverModes = v))} />
          </Field>
        </div>
        <Ranges label="사용할 수 있는 시간" hint="비우면 항상 쓸 수 있습니다" value={l.operatingHours} issues={at('operatingHours')} onChange={(v) => set((d) => setOrDelete(d, 'operatingHours', v))} />
        <UsedBy users={usersOf('locker', l.id)} />
      </section>
    </>
  );
}

function InfraForm({ x, onRename }) {
  const u = x.item;
  const set = (fn) => edit((d) => fn(d.units[x.i]), x.file.path);
  const at = (...p) => issuesAt(x.file.issues, 'units', x.i, ...p);
  return (
    <section>
      <h3>{u.name}</h3>
      <ItemIssues issues={at()} shown={['id']} />
      <div class="grid">
        <Common x={x} set={set} at={at} onRename={onRename} />
        <PositionFields label="설치 위치" loc={u.location} onChange={(v) => set((d) => (d.location = v))} />
      </div>
    </section>
  );
}

// 칸 옆에 따로 보여 주지 않는 검증 결과만 위에 모은다
function ItemIssues({ issues, shown }) {
  return issues
    .filter((i) => !shown.includes(i.path[2]) && !i.msg.includes("'lockers'")) // 보관함이 없다는 안내는 보관함 목록 옆에 있다
    .map((i) => <div class="err">{i.msg.includes("'staffHours'") ? '현장요원 근무 시간을 하나 이상 넣으세요' : i.msg}</div>);
}

function Common({ x, set, at, onRename }) {
  const rename = (v) => {
    const before = x.item.id;
    renameItem(x, v);
    if (x.item.id === before) return false;
    onRename({ type: x.type, id: x.item.id });
  };
  return (
    <>
      <Field label="이름">
        <Text value={x.item.name} onChange={(v) => set((d) => (d.name = v))} />
      </Field>
      <Field label="id" hint="바꾸면 쓰는 곳도 함께 고칩니다" issues={at('id')}>
        <Text mono value={x.item.id} onChange={rename} />
      </Field>
      <Check label="사용" hint="끄면 플랫폼이 쓰지 않습니다" on={x.item.enabled !== false} onChange={(v) => set((d) => setOrDelete(d, 'enabled', v ? undefined : false))} />
      <Field label="저장되는 파일">
        <span class="mono">{x.file.path}</span>
      </Field>
    </>
  );
}

function Check({ label, hint, on, onChange }) {
  return (
    <div class="field">
      <label class="check">
        <input type="checkbox" checked={on} onChange={(e) => onChange(e.currentTarget.checked)} /> {label}
      </label>
      {hint && <span class="hint">{hint}</span>}
    </div>
  );
}

function PositionFields({ label, loc, onChange }) {
  if (!loc) return null;
  const [lat, lon] = latLngOf(loc);
  const r7 = (v) => Math.round(v * 1e7) / 1e7;
  return (
    <>
      <Field label={`${label}: 위도`}>
        <Num step="any" value={r7(lat)} onChange={(v) => onChange(moved(loc, v, lon))} />
      </Field>
      <Field label={`${label}: 경도`}>
        <Num step="any" value={r7(lon)} onChange={(v) => onChange(moved(loc, lat, v))} />
      </Field>
    </>
  );
}

// 배송로봇이 출발하는 로봇 거점은 중계거점과 따로 있다. 얼마나 떨어졌는지 보여 주고 고치러 가게 한다
function NearestBase({ loc, onOpenSite }) {
  const near = loc && basesNear(loc, Infinity)[0];
  if (!near) return null;
  return (
    <div class="field">
      <span class="lbl">가장 가까운 로봇 거점</span>
      <div class="btn-row">
        <span>
          {near.name || near.id} · {distanceText(metersBetween(loc, near.location))}
        </span>
        {siteFileOf(near.id) && (
          <button class="small" onClick={() => onOpenSite(near.id)}>
            로봇 거점 위치 고치기
          </button>
        )}
      </div>
      <span class="hint">배송로봇이 출발하는 곳입니다. 배송로봇 서비스에는 이 위치가 쓰입니다</span>
    </div>
  );
}

// ODD 구역 고르기. 위치를 담는 구역이 다르면 알려 준다
function ZoneField({ label, value, loc, kind, optional, onChange }) {
  const zones = zoneList();
  const best = loc && zoneAt(loc, zones, kind);
  const known = zones.some((z) => z.id === value);
  return (
    <div class="field">
      <Field label={label}>
        <Select value={value} options={zones.map((z) => [z.id, z.name || z.id])} placeholder="고르세요" onChange={onChange} />
      </Field>
      {!known && (value || !optional) && <span class="v-warn">{value ? `ODD 목록에 없는 구역입니다: ${value}` : '구역을 골라야 플랫폼이 쓸 수 있습니다'}</span>}
      {best && best.id !== value && (
        <button class="small" onClick={() => onChange(best.id)}>
          이 위치의 구역 ‘{best.name || best.id}’ 쓰기
        </button>
      )}
    </div>
  );
}

// HH:MM-HH:MM 목록. 끝 시각의 자정은 24:00으로 적는다
function Ranges({ label, hint, value, issues, onChange }) {
  const list = value || [];
  const put = (i, from, to) => onChange(list.map((r, j) => (j === i ? `${from}-${to === '00:00' ? '24:00' : to}` : r)));
  return (
    <div class="field gap-top">
      <span class="lbl">{label}</span>
      {list.map((r, i) => {
        const [from, to] = String(r).split('-');
        return (
          <div class="hours-row">
            <Time value={from} onChange={(v) => put(i, v, to)} />
            <span>~</span>
            <Time value={to === '24:00' ? '00:00' : to} onChange={(v) => put(i, from, v)} />
            <button class="icon danger" aria-label="이 시간대 삭제" onClick={() => onChange(list.filter((_, j) => j !== i))}>
              ✕
            </button>
          </div>
        );
      })}
      {issues.map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      {hint && <span class="hint">{hint}</span>}
      <div>
        <button class="small" onClick={() => onChange([...list, '09:00-18:00'])}>
          + 시간대 추가
        </button>
      </div>
    </div>
  );
}

function UsedBy({ users }) {
  return (
    <p class="small">
      <span class="muted">쓰는 곳:</span> {users.join(', ') || '아직 없음'}
    </p>
  );
}
