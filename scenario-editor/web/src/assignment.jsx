// 할당 (Assignment): 등록한 차량을 PBV 노선·DRT·배송로봇 서비스에 요일·시간별로 배정한다.
// 실시간 배차는 플랫폼이 이 할당 안에서 한다.
import { useState } from 'preact/hooks';
import { Field, Text, Select, Chips, Time, issuesAt, setOrDelete } from './form.jsx';
import { edit, context, setActive, state } from './store.js';
import { DAYS, DAY_LABEL, SERVICE_NEEDS, SERVICE_TYPE_OF_KIND, slots } from './rules.js';

const KIND_OPTS = [
  ['pbvRoute', 'PBV 노선'],
  ['drt', 'DRT'],
  ['robotDelivery', '배송로봇 배송'],
];
const KIND_LABEL = Object.fromEntries(KIND_OPTS);
const COLORS = ['#2563eb', '#7c3aed', '#059669', '#d97706', '#db2777', '#0891b2', '#65a30d', '#9333ea'];
const DAY_OPTS = DAYS.map((d) => [d, DAY_LABEL[d]]);

function serviceOptions(kind, ctx) {
  if (kind === 'pbvRoute') return [...ctx.routes.values()].map((r) => [r.metadata.id, `${r.metadata.id} · ${r.metadata.title}`]);
  const want = SERVICE_TYPE_OF_KIND[kind];
  return [...ctx.registry.services.values()].filter((s) => s.serviceType === want).map((s) => [s.metadata.id, `${s.metadata.id} · ${s.metadata.title}`]);
}

export function AssignmentEditor({ file }) {
  const doc = file.doc;
  const up = (fn) => edit(fn, file.path);
  const ctx = context();
  const issues = file.issues;
  const entries = doc.entries || [];
  const agents = [...ctx.registry.agents.values()];
  const [day, setDay] = useState('mon');

  const addEntry = (kind) => {
    const opts = serviceOptions(kind, ctx);
    up((d) => (d.entries ||= []).push({ service: { kind, ref: opts[0]?.[0] || '' }, agents: [], days: ['mon', 'tue', 'wed', 'thu', 'fri'], from: '09:00', to: '18:00' }));
  };
  const openRef = (kind, ref) => {
    const f = state.files.find((x) => (kind === 'pbvRoute' ? x.doc?.kind === 'Route' : x.doc?.kind === 'ServiceConfig') && x.doc.metadata?.id === ref);
    if (f) setActive(f.path);
  };

  return (
    <div class="editor one-col">
      <section>
        <h3>할당 정보</h3>
        <div class="grid g4">
          <Field label="id" issues={issuesAt(issues, 'metadata', 'id')}>
            <Text mono value={doc.metadata?.id} onChange={(v) => up((d) => (d.metadata.id = v))} />
          </Field>
          <Field label="이름">
            <Text value={doc.metadata?.title} onChange={(v) => up((d) => (d.metadata.title = v))} />
          </Field>
          <Field label="적용 시작일" issues={issuesAt(issues, 'validFrom')}>
            <input type="date" value={doc.validFrom} onChange={(e) => up((d) => (d.validFrom = e.currentTarget.value))} />
          </Field>
          <Field label="적용 종료일" issues={issuesAt(issues, 'validTo')}>
            <input type="date" value={doc.validTo} onChange={(e) => up((d) => (d.validTo = e.currentTarget.value))} />
          </Field>
        </div>
      </section>
      <section>
        <h3>
          배정
          <span class="h-btns">
            {KIND_OPTS.map(([k, l]) => (
              <button class="small" onClick={() => addEntry(k)}>
                + {l}
              </button>
            ))}
          </span>
        </h3>
        {!agents.length && <p class="err">차량 등록 파일이 없습니다. ‘차량·로봇 등록’에서 먼저 차량을 등록하세요.</p>}
        <div class="entries">
          {entries.map((e, i) => {
            const [type, caps] = SERVICE_NEEDS[e.service.kind] || ['', []];
            const fit = agents.filter((a) => a.type === type);
            const bad = issuesAt(issues, 'entries', i);
            const allDay = !e.from;
            const everyDay = !e.days;
            return (
              <div class={`entry${bad.length ? ' bad' : ''}`} style={{ borderLeftColor: COLORS[i % COLORS.length] }}>
                <div class="entry-head">
                  <b>항목 {i + 1}</b>
                  <Select
                    value={e.service.kind}
                    options={KIND_OPTS}
                    onChange={(v) =>
                      up((d) => {
                        d.entries[i].service = { kind: v, ref: serviceOptions(v, ctx)[0]?.[0] || '' };
                        d.entries[i].agents = [];
                      })
                    }
                  />
                  <Select value={e.service.ref} options={serviceOptions(e.service.kind, ctx)} placeholder="서비스 선택" onChange={(v) => up((d) => (d.entries[i].service.ref = v))} />
                  <button class="link" onClick={() => openRef(e.service.kind, e.service.ref)}>
                    열기
                  </button>
                  <span class="grow" />
                  <button class="icon" title="복제" onClick={() => up((d) => d.entries.splice(i + 1, 0, structuredClone(d.entries[i])))}>
                    ⧉
                  </button>
                  <button class="icon danger" title="삭제" onClick={() => up((d) => d.entries.splice(i, 1))}>
                    ✕
                  </button>
                </div>
                <div class="entry-body">
                  <Field label={`차량 (${type === 'pbv' ? 'PBV' : '배송로봇'}, 필요 능력 ${caps.join(', ')})`} wide>
                    <Chips value={e.agents} options={fit.map((a) => [a.id, a.id])} onChange={(v) => up((d) => (d.entries[i].agents = v))} />
                  </Field>
                  <Field label="요일">
                    <label class="inline">
                      <input type="checkbox" checked={everyDay} onChange={(ev) => up((d) => (ev.currentTarget.checked ? delete d.entries[i].days : (d.entries[i].days = [...DAYS])))} /> 매일
                    </label>
                    {!everyDay && <Chips value={e.days} options={DAY_OPTS} onChange={(v) => up((d) => setOrDelete(d.entries[i], 'days', v))} />}
                  </Field>
                  <Field label="시간 (한국 표준시)">
                    <label class="inline">
                      <input
                        type="checkbox"
                        checked={allDay}
                        onChange={(ev) =>
                          up((d) => {
                            if (ev.currentTarget.checked) {
                              delete d.entries[i].from;
                              delete d.entries[i].to;
                            } else Object.assign(d.entries[i], { from: '09:00', to: '18:00' });
                          })
                        }
                      />{' '}
                      종일
                    </label>
                    {!allDay && (
                      <span class="inline">
                        <Time value={e.from} onChange={(v) => up((d) => (d.entries[i].from = v))} /> ~ <Time value={e.to} onChange={(v) => up((d) => (d.entries[i].to = v))} />
                      </span>
                    )}
                  </Field>
                </div>
                {bad.map((x) => (
                  <div class="err">{x.msg}</div>
                ))}
              </div>
            );
          })}
        </div>
      </section>
      <section>
        <h3>
          차량별 하루 배정표
          <span class="h-btns">
            <Chips value={[day]} options={DAY_OPTS} onChange={(v) => v.length && setDay(v.find((x) => x !== day) || day)} />
          </span>
        </h3>
        <Timeline entries={entries} agents={agents} day={day} />
      </section>
    </div>
  );
}

function Timeline({ entries, agents, day }) {
  const rows = agents.map((a) => {
    const bars = [];
    entries.forEach((e, i) => {
      if (!(e.agents || []).includes(a.id)) return;
      for (const [d, s, t] of slots(e)) if (d === day) bars.push({ s, t, i, label: `${KIND_LABEL[e.service.kind]} ${e.service.ref}` });
    });
    bars.forEach((b) => (b.overlap = bars.some((o) => o !== b && o.s < b.t && b.s < o.t)));
    return { a, bars };
  });
  const pct = (m) => `${(m / 1440) * 100}%`;
  return (
    <div class="timeline">
      <div class="tl-row tl-axis">
        <span class="tl-name" />
        <div class="tl-track">
          {[0, 3, 6, 9, 12, 15, 18, 21, 24].map((h) => (
            <span class="tl-tick" style={{ left: pct(h * 60) }}>
              {h}
            </span>
          ))}
        </div>
      </div>
      {rows.map(({ a, bars }) => (
        <div class="tl-row">
          <span class="tl-name mono" title={a.name}>
            {a.id}
          </span>
          <div class="tl-track">
            {bars.map((b) => (
              <span class={`tl-bar${b.overlap ? ' overlap' : ''}`} style={{ left: pct(b.s), width: pct(b.t - b.s), background: COLORS[b.i % COLORS.length] }} title={`${b.label} ${fmt(b.s)}~${fmt(b.t)}`}>
                {b.label}
              </span>
            ))}
          </div>
        </div>
      ))}
      {!rows.length && <p class="muted">등록된 차량이 없습니다.</p>}
    </div>
  );
}
const fmt = (m) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`;
