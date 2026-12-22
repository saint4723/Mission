// 차량·로봇 등록 (Fleet): 차고지·로봇 거점과 차량·로봇 목록
import { useState } from 'preact/hooks';
import { MapView } from './map.jsx';
import { Field, Text, Num, Select, Chips, issuesAt, setOrDelete } from './form.jsx';
import { edit, frameFor, mapIdOf, state } from './store.js';
import { MapOrigin } from './common.jsx';
import { newAgent, CAPABILITIES } from './newdocs.js';
import { OddCapFields, oddText } from './odd.jsx';

const SITE_KINDS = [
  ['depot', '차고지'],
  ['robotBase', '로봇 거점'],
];
const TYPE_LABEL = { pbv: 'PBV', robot: '배송로봇' };

export function FleetEditor({ file }) {
  const doc = file.doc;
  const up = (fn) => edit(fn, file.path);
  const [adding, setAdding] = useState(null); // 지도에 찍을 거점 종류
  const [selSite, setSelSite] = useState(null);
  const [open, setOpen] = useState(null); // 펼친 차량 번호
  const mapId = mapIdOf(doc);
  const frame = frameFor(mapId);
  const issues = file.issues;
  const sites = doc.sites || [];
  const agents = doc.agents || [];

  const addSite = (lat, lon) => {
    if (!adding) return;
    const prefix = adding === 'depot' ? 'depot' : 'base';
    const ids = new Set(sites.map((s) => s.id));
    let n = 1;
    while (ids.has(`${prefix}-${String(n).padStart(2, '0')}`)) n++;
    setSelSite(sites.length);
    up((d) => (d.sites ||= []).push({ id: `${prefix}-${String(n).padStart(2, '0')}`, name: adding === 'depot' ? `차고지 ${n}` : `로봇 거점 ${n}`, kind: adding, location: frame.location(lat, lon) }));
    setAdding(null);
  };
  const points = sites.map((s, i) => ({
    key: String(i),
    loc: s.location,
    label: s.name || s.id,
    kind: s.kind === 'depot' ? 'depot' : 'hub',
    draggable: true,
    selected: selSite === i,
    title: `${s.id} · 소속 ${agents.filter((a) => a.home === s.id).length}대`,
  }));
  const siteOpts = sites.map((s) => [s.id, `${s.id} · ${s.name}`]);
  const used = new Set(state.files.filter((f) => f.doc?.kind === 'Assignment').flatMap((f) => f.doc.entries || []).flatMap((e) => e.agents || []));

  return (
    <div class="editor two-col">
      <div class="col-map">
        <div class="toolbar">
          <span>거점 추가:</span>
          <div class="seg">
            <button class={adding === 'depot' ? 'on' : ''} onClick={() => setAdding(adding === 'depot' ? null : 'depot')}>
              차고지
            </button>
            <button class={adding === 'robotBase' ? 'on' : ''} onClick={() => setAdding(adding === 'robotBase' ? null : 'robotBase')}>
              로봇 거점
            </button>
          </div>
          <span class="muted">
            PBV {agents.filter((a) => a.type === 'pbv').length}대 · 배송로봇 {agents.filter((a) => a.type === 'robot').length}대
          </span>
        </div>
        <MapView
          frame={frame}
          fitKey={file.path}
          points={points}
          onMapClick={addSite}
          onPointClick={(k) => setSelSite(Number(k))}
          onPointDrag={(k, lat, lon) => up((d) => (d.sites[Number(k)].location = frame.location(lat, lon)))}
          onPointContext={(k) => up((d) => d.sites.splice(Number(k), 1))}
          hint={adding ? '지도를 눌러 거점 위치 지정' : '거점은 끌어서 옮기고 우클릭으로 삭제합니다'}
        />
        <MapOrigin mapId={mapId} />
      </div>
      <div class="col-form">
        <section>
          <h3>등록 정보</h3>
          <div class="grid">
            <Field label="id" issues={issuesAt(issues, 'metadata', 'id')}>
              <Text mono value={doc.metadata?.id} onChange={(v) => up((d) => (d.metadata.id = v))} />
            </Field>
            <Field label="이름">
              <Text value={doc.metadata?.title} onChange={(v) => up((d) => (d.metadata.title = v))} />
            </Field>
          </div>
        </section>
        <section>
          <h3>차고지·거점</h3>
          {issuesAt(issues, 'sites').map((i) => (
            <div class="err">{i.msg}</div>
          ))}
          <table class="tbl">
            <thead>
              <tr>
                <th>id</th>
                <th>이름</th>
                <th>종류</th>
                <th>소속</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {sites.map((s, i) => (
                <tr class={selSite === i ? 'sel' : ''} onClick={() => setSelSite(i)}>
                  <td>
                    <Text mono value={s.id} onChange={(v) => up((d) => {
                      for (const a of d.agents || []) if (a.home === d.sites[i].id) a.home = v;
                      d.sites[i].id = v;
                    })} />
                  </td>
                  <td>
                    <Text value={s.name} onChange={(v) => up((d) => (d.sites[i].name = v))} />
                  </td>
                  <td>
                    <Select value={s.kind} options={SITE_KINDS} onChange={(v) => up((d) => (d.sites[i].kind = v))} />
                  </td>
                  <td class="c">{agents.filter((a) => a.home === s.id).length}</td>
                  <td class="row-btns">
                    <button class="icon danger" title="삭제" onClick={(e) => (e.stopPropagation(), up((d) => d.sites.splice(i, 1)))}>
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
              <button class="small" onClick={() => (setOpen(agents.length), up((d) => (d.agents ||= []).push(newAgent('pbv', new Set(agents.map((a) => a.id)), sites.find((s) => s.kind === 'depot')?.id))))}>
                + PBV
              </button>
              <button class="small" onClick={() => (setOpen(agents.length), up((d) => (d.agents ||= []).push(newAgent('robot', new Set(agents.map((a) => a.id)), sites.find((s) => s.kind === 'robotBase')?.id))))}>
                + 배송로봇
              </button>
            </span>
          </h3>
          {issuesAt(issues, 'agents')
            .filter((i) => i.path.length <= 1)
            .map((i) => (
              <div class="err">{i.msg}</div>
            ))}
          <div class="cards">
            {agents.map((a, i) => {
              const bad = issuesAt(issues, 'agents', i);
              return (
                <div class={`card${bad.length ? ' bad' : ''}`}>
                  <div class="card-head" onClick={() => setOpen(open === i ? null : i)}>
                    <span class={`badge ${a.type}`}>{TYPE_LABEL[a.type] || a.type}</span>
                    <b class="mono">{a.id}</b>
                    <span>{a.name}</span>
                    <span class="muted">
                      {a.type === 'pbv' ? `정원 ${a.passengerCapacity ?? '?'}명` : a.cargo ? `${a.cargo.maxWeightKg}kg ${(a.cargo.sizes || []).join('/')}` : ''}
                      {a.home ? ` · ${a.home}` : ''}
                      {used.has(a.id) ? ' · 할당됨' : ''}
                      {` · ${oddText(a.odd)}`}
                    </span>
                    <span class="grow" />
                    <button class="icon danger" title="삭제" onClick={(e) => (e.stopPropagation(), up((d) => d.agents.splice(i, 1)), setOpen(null))}>
                      ✕
                    </button>
                  </div>
                  {bad.map((x) => (
                    <div class="err">{x.msg}</div>
                  ))}
                  {open === i && <AgentForm a={a} i={i} up={up} siteOpts={siteOpts} />}
                </div>
              );
            })}
          </div>
        </section>
      </div>
    </div>
  );
}

function AgentForm({ a, i, up, siteOpts }) {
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
      <Field label="소속 거점">
        <Select value={a.home} options={siteOpts} placeholder="없음" onChange={(v) => set((x) => setOrDelete(x, 'home', v))} />
      </Field>
      <Field label="능력" wide hint="할당할 때 서비스에 필요한 능력이 있는지 확인합니다">
        <Chips value={a.capabilities} options={CAPABILITIES[a.type] || []} onChange={(v) => set((x) => (x.capabilities = v))} />
      </Field>
      {a.type === 'pbv' ? (
        <Field label="승객 정원">
          <Num integer min={1} value={a.passengerCapacity} onChange={(v) => set((x) => (x.passengerCapacity = v))} />
        </Field>
      ) : (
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
        </>
      )}
      <OddCapFields odd={a.odd} robot={a.type === 'robot'} onChange={(v) => set((x) => setOrDelete(x, 'odd', v))} />
      <Field label="VDA 5050 제조사">
        <Text value={a.vda5050?.manufacturer} onChange={(v) => set((x) => (v ? ((x.vda5050 ||= { serialNumber: x.id }).manufacturer = v) : delete x.vda5050))} />
      </Field>
      <Field label="VDA 5050 일련번호">
        <Text value={a.vda5050?.serialNumber} onChange={(v) => set((x) => (v ? ((x.vda5050 ||= { manufacturer: '' }).serialNumber = v) : delete x.vda5050))} />
      </Field>
    </div>
  );
}
