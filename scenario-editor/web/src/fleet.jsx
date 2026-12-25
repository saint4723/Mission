// 차량·로봇 등록 (Fleet): 차고지·로봇 거점과 차량·로봇 목록.
// 거점과 차량은 파일을 넘어 서로 가리키므로 모든 파일의 항목을 한 화면에 보여 준다.
import { useState, useEffect, useRef } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Select, Chips, issuesAt, setOrDelete } from './form.jsx';
import { edit, addDoc, notify, frameFor, mapIdOf, state, context } from './store.js';
import { MapOrigin } from './common.jsx';
import { newAgent, newFleet, newSite, CAPABILITIES } from './newdocs.js';
import { titleOf } from './kinds.js';
import { SharedIds } from './shared.jsx';
import { mergeFleets, canMerge } from './save.js';
import { HomePick, SITE_LABEL } from './sites.jsx';
import { OddCapFields, oddText } from './odd.jsx';

const SITE_KINDS = Object.entries(SITE_LABEL);
const TYPE_LABEL = { pbv: 'PBV', robot: '배송로봇' };

const fleetFiles = () => state.files.filter((f) => f.doc?.kind === 'Fleet');
const asLatLon = (loc) => {
  if (!loc) return null;
  const [lat, lon] = frameFor(loc.mapId).latLngOf(loc);
  return { lat, lon };
};
// 여러 파일의 항목을 { file, i, item, key }로 편다
const itemsOf = (files, list) => files.flatMap((file) => (Array.isArray(file.doc[list]) ? file.doc[list] : []).map((item, i) => ({ file, i, item, key: `${file.path}|${i}` })));
// 고친 파일을 Ctrl+Z로 되돌릴 수 있게 활성 파일로 둔다
const editIn = (file, fn) => {
  state.active = file.path;
  edit(fn, file.path);
};
const sameSites = (id) => itemsOf(fleetFiles().filter((f) => !f.errors.length), 'sites').filter((x) => x.item?.id === id);

// 이 거점을 쓰는 곳: 소속 차량과 서비스
function usersOf(id) {
  const out = [];
  for (const { doc } of state.files) {
    if (doc?.kind === 'Fleet') for (const a of doc.agents || []) if (a?.home === id) out.push(a.id);
    if (doc?.kind === 'ServiceConfig' && (doc.pbvRoute?.depot === id || doc.robotDelivery?.hubs?.includes(id))) out.push(doc.metadata?.title || doc.metadata?.id);
  }
  return out;
}

// 거점 id를 바꾸고 쓰는 곳도 따라 바꾼다. 같은 id가 다른 파일에도 있으면 어느 쪽을 가리키는지 알 수 없으므로 이 파일 안만 바꾼다
function renameSite({ file, i, item }, id) {
  const old = item.id;
  if (!id || sameSites(id).length) {
    notify(id ? `이미 있는 id입니다: ${id}` : 'id를 비울 수 없습니다', 'error');
    return false;
  }
  const alone = sameSites(old).length === 1;
  for (const f of state.files) {
    if (f === file || !alone || f.errors.length) continue;
    const d = f.doc;
    if (d?.kind === 'Fleet' && (d.agents || []).some((a) => a.home === old)) edit((x) => x.agents.forEach((a) => a.home === old && (a.home = id)), f.path);
    if (d?.kind === 'ServiceConfig' && d.pbvRoute?.depot === old) edit((x) => (x.pbvRoute.depot = id), f.path);
    if (d?.kind === 'ServiceConfig' && d.robotDelivery?.hubs?.includes(old)) edit((x) => (x.robotDelivery.hubs = x.robotDelivery.hubs.map((h) => (h === old ? id : h))), f.path);
  }
  editIn(file, (d) => {
    for (const a of d.agents || []) if (a.home === old) a.home = id;
    d.sites[i].id = id;
  });
}

// ‘차량·로봇’ 메뉴: 모든 차량 등록 파일을 함께 보인다
// open: { path } 관제 화면이 연 파일 | { site } 서비스 화면에서 고치러 온 거점 (onBack으로 돌아간다)
export function FleetScreen({ open, onBack }) {
  const all = fleetFiles();
  const files = all.filter((f) => !f.errors.length);
  const broken = all.filter((f) => f.errors.length);
  const n = files.reduce((sum, f) => sum + f.issues.length, 0);
  const shared = files.find((f) => f.issues.some((i) => i.shared));
  const create = () => {
    const keep = state.active;
    addDoc(newFleet(new Set(state.files.map((x) => x.doc?.metadata?.id).filter(Boolean))), '# 차량·로봇 등록 (서비스 에디터에서 만듦)');
    state.active = keep;
  };
  return (
    <div class="screen">
      <div class="screen-bar">
        {onBack && <button onClick={onBack}>← 서비스 설정으로 돌아가기</button>}
        <b>차량·로봇 등록</b>
        {files.length > 1 && <span class="muted">파일 {files.length}개를 함께 보여 줍니다</span>}
        {files.length > 0 && <span class={`status ${n ? 'bad' : 'ok'}`}>{n ? `확인 필요 ${n}건` : '검증 통과'}</span>}
      </div>
      {broken.map((f) => (
        <div class="err pad-x">{f.path}: YAML을 읽지 못했습니다. ‘파일’ 메뉴에서 고치세요.</div>
      ))}
      {shared && <SharedIds file={shared} />}
      {files.length > 1 && <MergeBox files={files} blocked={!!shared || broken.length > 0} />}
      <div class="screen-body">{files.length ? <FleetEditor files={files} open={open} /> : <div class="pad">차량·로봇 등록 파일이 없습니다. <button onClick={create}>+ 새 차량·로봇 등록 파일</button></div>}</div>
    </div>
  );
}

// 차량 파일이 여러 개일 때: 하나로 합치기. 남길 파일을 누르면 바로 저장까지 한다
function MergeBox({ files, blocked }) {
  const merge = (target) => {
    const others = files.filter((f) => f !== target);
    const ok = confirm(`차량 파일을 ${target.path} 하나로 합칩니다.\n\n· 차고지·거점과 차량을 모두 옮기고 바로 저장합니다.\n· 합친 뒤 지우는 파일: ${others.map((f) => f.path).join(', ')}\n· id는 그대로라 배정과 서비스 설정은 바뀌지 않습니다.\n· 파일 중간에 적은 주석(#)은 사라집니다.`);
    if (ok) mergeFleets(target, others);
  };
  return (
    <div class="merge-box">
      <span>차량 파일이 {files.length}개로 나뉘어 있습니다. 하나로 합칠 수 있습니다.</span>
      {!canMerge() ? (
        <b>먼저 ‘저장소 폴더 열기’나 ‘GitHub 연결’로 파일을 불러오세요.</b>
      ) : blocked ? (
        <b>먼저 위의 겹치는 id나 읽지 못한 파일을 정리하세요.</b>
      ) : (
        files.map((f) => (
          <button class="small" disabled={state.backend.busy} title={f.path} onClick={() => merge(f)}>
            ‘{titleOf(f.doc, f.path)}’에 모두 모으기
          </button>
        ))
      )}
    </div>
  );
}

// files의 거점과 차량을 한 화면에서 고친다. 고친 내용은 그 항목이 든 파일에 쓴다
export function FleetEditor({ files, open: want }) {
  const [adding, setAdding] = useState(null); // 지도에 찍을 거점 종류
  const [selSite, setSelSite] = useState(() => (want?.site ? itemsOf(files, 'sites').find((x) => x.item.id === want.site)?.key : null)); // 거점의 key
  const [open, setOpen] = useState(null); // 펼친 차량의 key
  const [homing, setHoming] = useState(null); // 지도에서 소속 거점을 고르는 차량의 key
  const [pick, setPick] = useState(want?.path); // 새 항목을 넣을 파일
  const [focus, setFocus] = useState(null);
  const root = useRef(null);
  const target = files.find((f) => f.path === pick) || files[0];
  const many = files.length > 1;
  const { registry } = context();
  const sites = itemsOf(files, 'sites');
  const agents = itemsOf(files, 'agents');
  const mapId = mapIdOf(sites.map((x) => x.item));
  const frame = frameFor(mapId);
  const homer = agents.find((x) => x.key === homing);

  useEffect(() => {
    const at = sites.find((x) => x.key === selSite);
    if (want?.site && at?.item.location) setFocus({ key: Date.now(), loc: asLatLon(at.item.location), zoom: 16 });
    if (want?.path && many) root.current.querySelector(`[data-file="${CSS.escape(want.path)}"]`)?.scrollIntoView();
  }, []);
  useEffect(() => root.current.querySelector('tr.sel')?.scrollIntoView({ block: 'nearest' }), [selSite]);

  const addSite = (lat, lon) => {
    if (!adding) return;
    setSelSite(`${target.path}|${(target.doc.sites || []).length}`);
    editIn(target, (d) => (d.sites ||= []).push(newSite(adding, new Set(registry.sites.keys()), frame.location(lat, lon))));
    setAdding(null);
  };
  const removeSite = ({ file, i, item }) => {
    const users = usersOf(item.id);
    if (users.length && sameSites(item.id).length === 1) return notify(`‘${item.name || item.id}’을 쓰는 곳이 있어 지우지 않았습니다. 먼저 다른 거점으로 바꾸세요: ${users.join(', ')}`, 'error');
    editIn(file, (d) => d.sites.splice(i, 1));
    setSelSite(null);
  };
  const addAgent = (type) => {
    const kind = type === 'pbv' ? 'depot' : 'robotBase';
    const home = (target.doc.sites || []).find((s) => s.kind === kind)?.id;
    setHoming(null);
    setOpen(`${target.path}|${(target.doc.agents || []).length}`);
    editIn(target, (d) => (d.agents ||= []).push(newAgent(type, new Set(registry.agents.keys()), home)));
  };
  const setHome = ({ file, i }, v) => editIn(file, (d) => setOrDelete(d.agents[i], 'home', v));
  const toggleCard = (key) => (setOpen(open === key ? null : key), setHoming(null));
  const residents = (id) => [...registry.agents.values()].filter((a) => a.home === id).length;

  const points = sites.map(({ item: s, key }) => ({
    key,
    loc: asLatLon(s.location),
    label: s.name || s.id,
    kind: s.kind === 'depot' ? 'depot' : 'hub',
    draggable: !homer,
    selected: homer ? homer.item.home === s.id : selSite === key,
    title: `${s.id} · 소속 ${residents(s.id)}대`,
  }));
  // 파일 하나만 볼 때도 소속은 다른 파일의 거점으로 정할 수 있으므로 함께 보인다
  if (homer) {
    for (const s of registry.sites.values()) if (!sites.some((x) => x.item.id === s.id)) points.push({ key: `other:${s.id}`, loc: asLatLon(s.location), label: s.name || s.id, kind: s.kind === 'depot' ? 'depot' : 'hub', selected: homer.item.home === s.id, title: `${s.id} · 다른 차량 등록 파일의 거점` });
  }
  const siteAt = (key) => sites.find((x) => x.key === key);
  const onPoint = (k) => {
    if (!homer) return setSelSite(k);
    setHome(homer, k.startsWith('other:') ? k.slice(6) : siteAt(k).item.id);
    setHoming(null);
  };
  const used = new Set(state.files.filter((f) => f.doc?.kind === 'Assignment').flatMap((f) => f.doc.entries || []).flatMap((e) => e.agents || []));
  const count = (type) => agents.filter((x) => x.item.type === type).length;

  return (
    <div class="editor two-col" ref={root}>
      <div class="col-map">
        <div class="toolbar">
          <span>거점 추가:</span>
          <div class="seg">
            {SITE_KINDS.map(([kind, word]) => (
              <button class={adding === kind ? 'on' : ''} onClick={() => (setHoming(null), setAdding(adding === kind ? null : kind))}>
                {word}
              </button>
            ))}
          </div>
          <span class="muted">
            PBV {count('pbv')}대 · 배송로봇 {count('robot')}대
          </span>
        </div>
        <MapView
          frame={frame}
          fitKey={`fleet:${files.map((f) => f.path).join()}:${!!homer}`}
          focus={focus}
          placing={!!adding}
          points={points}
          onMapClick={addSite}
          onPointClick={onPoint}
          onPointDrag={(k, lat, lon) => {
            const x = siteAt(k);
            if (x) editIn(x.file, (d) => (d.sites[x.i].location = frameFor(x.item.location.mapId).location(lat, lon)));
          }}
          onPointContext={(k) => !homer && removeSite(siteAt(k))}
          hint={homer ? `${homer.item.id}의 소속 거점을 지도에서 누르세요` : adding ? '지도를 눌러 거점 위치 지정' : '거점은 끌어서 옮기고 우클릭으로 삭제합니다'}
        />
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        {many && (
          <section>
            <Field label="새 거점·차량을 넣을 파일">
              <Select value={target.path} options={files.map((f) => [f.path, `${titleOf(f.doc, f.path)} (${f.path})`])} onChange={setPick} />
            </Field>
          </section>
        )}
        <section>
          <h3>차고지·거점</h3>
          {files.flatMap((f) => issuesAt(f.issues, 'sites')).map((i) => (
            <div class="err">{i.msg}</div>
          ))}
          <table class="tbl">
            <thead>
              <tr>
                <th>id</th>
                <th>이름</th>
                <th>종류</th>
                <th>소속</th>
                {many && <th>파일</th>}
                <th />
              </tr>
            </thead>
            <tbody>
              {sites.map((x) => (
                <tr key={x.key} class={selSite === x.key ? 'sel' : ''} onClick={() => setSelSite(x.key)}>
                  <td>
                    <Text mono value={x.item.id} onChange={(v) => renameSite(x, v)} />
                  </td>
                  <td>
                    <Text value={x.item.name} onChange={(v) => editIn(x.file, (d) => (d.sites[x.i].name = v))} />
                  </td>
                  <td>
                    <Select value={x.item.kind} options={SITE_KINDS} onChange={(v) => editIn(x.file, (d) => (d.sites[x.i].kind = v))} />
                  </td>
                  <td class="c">{residents(x.item.id)}</td>
                  {many && (
                    <td class="muted small" title={x.file.path}>
                      {titleOf(x.file.doc, x.file.path)}
                    </td>
                  )}
                  <td class="row-btns">
                    <button class="icon danger" title="삭제" onClick={(e) => (e.stopPropagation(), removeSite(x))}>
                      ✕
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {!sites.length && <p class="muted">위의 ‘거점 추가’를 누르고 지도에서 위치를 찍으세요.</p>}
        </section>
        <section>
          <h3>
            차량·로봇
            <span class="h-btns">
              <button class="small" onClick={() => addAgent('pbv')}>
                + PBV
              </button>
              <button class="small" onClick={() => addAgent('robot')}>
                + 배송로봇
              </button>
            </span>
          </h3>
          {files.map((file) => (
            <div data-file={file.path}>
              {many && (
                <div class="file-head">
                  <b>{titleOf(file.doc, file.path)}</b> <span class="muted small mono">{file.path}</span>
                </div>
              )}
              {issuesAt(file.issues, 'agents')
                .filter((i) => i.path.length <= 1)
                .map((i) => (
                  <div class="err">{i.msg}</div>
                ))}
              <div class="cards">
                {agents
                  .filter((x) => x.file === file)
                  .map(({ i, item: a, key }) => {
                    const bad = issuesAt(file.issues, 'agents', i);
                    return (
                      <div class={`card${bad.length ? ' bad' : ''}`} key={key}>
                        <div class="card-head" onClick={() => toggleCard(key)}>
                          <span class={`badge ${a.type}`}>{TYPE_LABEL[a.type] || a.type}</span>
                          <b class="mono">{a.id}</b>
                          <span>{a.name}</span>
                          <span class="muted">
                            {a.type === 'pbv' && !(a.cargo && !a.passengerCapacity) ? `정원 ${a.passengerCapacity ?? '?'}명` : a.cargo ? `${a.cargo.maxWeightKg}kg ${(a.cargo.sizes || []).join('/')}` : ''}
                            {a.home ? ` · ${registry.sites.get(a.home)?.name || a.home}` : ' · 소속 거점 없음'}
                            {used.has(a.id) ? ' · 할당됨' : ''}
                            {` · ${oddText(a.odd)}`}
                          </span>
                          <span class="grow" />
                          <button class="icon danger" title="삭제" onClick={(e) => (e.stopPropagation(), editIn(file, (d) => d.agents.splice(i, 1)), setOpen(null), setHoming(null))}>
                            ✕
                          </button>
                        </div>
                        {bad.map((x) => (
                          <div class="err">{x.msg}</div>
                        ))}
                        {open === key && <AgentForm a={a} i={i} up={(fn) => editIn(file, fn)} homing={homing === key} setHoming={(on) => (setAdding(null), setHoming(on ? key : null))} setHome={(v) => setHome({ file, i }, v)} />}
                      </div>
                    );
                  })}
              </div>
              {!(file.doc.agents || []).length && <p class="muted small">등록된 차량이 없습니다.</p>}
            </div>
          ))}
        </section>
        <section>
          <h3>{many ? '차량 등록 파일' : '등록 정보'}</h3>
          {files.map((file) => (
            <div class="grid">
              <Field label="id" hint={many ? file.path : ''} issues={issuesAt(file.issues, 'metadata', 'id')}>
                <Text mono value={file.doc.metadata?.id} onChange={(v) => editIn(file, (d) => (d.metadata.id = v))} />
              </Field>
              <Field label="이름">
                <Text value={file.doc.metadata?.title} onChange={(v) => editIn(file, (d) => (d.metadata.title = v))} />
              </Field>
            </div>
          ))}
        </section>
      </div>
    </div>
  );
}

function AgentForm({ a, i, up, homing, setHoming, setHome }) {
  const set = (fn) => up((d) => fn(d.agents[i]));
  return (
    <div class="grid card-body">
      <Field label="id">
        <Text mono value={a.id} onChange={(v) => set((x) => (x.id = v))} />
      </Field>
      <Field label="이름">
        <Text value={a.name} onChange={(v) => set((x) => (x.name = v))} />
      </Field>
      <Field label="종류">
        <Select
          value={a.type}
          options={[
            ['pbv', 'PBV'],
            ['robot', '배송로봇'],
          ]}
          onChange={(v) =>
            set((x) => {
              x.type = v;
              if (v === 'pbv') {
                delete x.cargo;
                x.passengerCapacity ??= 12;
              } else {
                delete x.passengerCapacity;
                x.cargo ??= { maxWeightKg: 20, sizes: ['S', 'M'] };
              }
            })
          }
        />
      </Field>
      <HomePick agent={a} onChange={setHome} picking={homing} setPicking={setHoming} />
      <Field label="능력" wide hint="할당할 때 서비스에 필요한 능력이 있는지 확인합니다">
        <Chips value={a.capabilities} options={CAPABILITIES[a.type] || []} onChange={(v) => set((x) => (x.capabilities = v))} />
      </Field>
      {a.type === 'pbv' && (
        <Field label="승객 정원">
          <Num integer min={0} value={a.passengerCapacity} onChange={(v) => set((x) => (x.passengerCapacity = v))} />
        </Field>
      )}
      {(a.type === 'robot' || a.cargo || (a.capabilities || []).includes('cargo.carry')) && (
        <>
          <Field label="최대 적재(kg)">
            <Num min={0.1} value={a.cargo?.maxWeightKg} onChange={(v) => set((x) => ((x.cargo ||= { sizes: ['S'] }).maxWeightKg = v))} />
          </Field>
          <Field label="화물 크기">
            <Chips value={a.cargo?.sizes || []} options={['S', 'M', 'L']} onChange={(v) => set((x) => ((x.cargo ||= { maxWeightKg: 20 }).sizes = v))} />
          </Field>
          <Field label="온도">
            <Chips
              value={a.cargo?.temperatures || []}
              options={[
                ['ambient', '상온'],
                ['chilled', '냉장'],
                ['frozen', '냉동'],
              ]}
              onChange={(v) => set((x) => setOrDelete((x.cargo ||= { maxWeightKg: 20, sizes: ['S'] }), 'temperatures', v))}
            />
          </Field>
          {a.type === 'pbv' && (
            <Field label="화물 구획 수" hint="따로 잠기는 칸의 수입니다. 이 수만큼 여러 배송을 함께 싣습니다">
              <Num integer min={1} value={a.cargo?.compartments ?? 1} onChange={(v) => set((x) => ((x.cargo ||= { maxWeightKg: 20, sizes: ['S'] }).compartments = v))} />
            </Field>
          )}
        </>
      )}
      <OddCapFields odd={a.odd} robot={a.type === 'robot'} onChange={(v) => set((x) => setOrDelete(x, 'odd', v))} />
    </div>
  );
}
