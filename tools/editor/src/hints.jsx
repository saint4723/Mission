// 파일 종류별 폼 맞춤: 태스크 카드, 태스크 참조 칩, 주문 파라미터 폼, 날짜시간 입력 등
import { useState } from 'preact/hooks';
import { Field, ObjectField, ScalarField, Select, TextInput, Errors, Help, match, LocationField } from './form.jsx';
import { setAt } from './yamlio.js';
import { pathKey } from './schema.js';
import { templateKey, NOTIFY_TARGETS, TRANSFER_METHODS, SERVICE_TYPES, serviceCandidates, latestTemplates } from './validate.js';
import * as ops from './ops.js';

export const EVENT_LABEL = {
  agentFailure: '에이전트 고장',
  deadlineRisk: '기한 위험',
  oddViolation: 'ODD 이탈',
  pathBlocked: '경로 차단',
  operatorRequest: '운영자 요청',
};
export const DO_LABEL = {
  holdSafe: '안전 대기',
  reassign: '재할당',
  replan: '재계획',
  resume: '재개',
  escalate: '운영자 이관',
  notify: '알림',
  skip: '건너뜀',
  cancel: '임무 취소',
};
export const INPUT_TYPE_LABEL = {
  string: '문자열',
  integer: '정수',
  number: '숫자',
  boolean: '참/거짓',
  datetime: '날짜시간',
  duration: '기간',
  location: '위치',
  zoneRef: 'ODD 구역',
  routeRef: '노선',
  parcel: '화물',
  relayHubRef: '중계거점',
  lockerRef: '무인보관함',
  transferMethod: '환적 방식',
};

export const TRANSFER_METHOD_LABEL = {
  staffManual: 'staffManual — 현장요원 수작업',
  lockerVia: 'lockerVia — 무인보관함 경유',
  robotBoarding: 'robotBoarding — 로봇 탑승',
  direct: 'direct — PBV·로봇 직접 환적',
};

export const SERVICE_TYPE_LABEL = {
  'passenger-transit': 'passenger-transit — PBV 단독 노선형',
  'parcel-delivery': 'parcel-delivery — 실외배송로봇 단독',
  'transfer-delivery': 'transfer-delivery — PBV와 배송로봇 연계',
};

export { agentKind, AGENT_LABEL } from './agent.js';
import { agentKind, AGENT_LABEL } from './agent.js';

export function makeHints(kind, data, fx) {
  const tasks = kind === 'MissionTemplate' ? data?.tasks || [] : [];
  const taskIds = tasks.map((t) => t?.id).filter(Boolean);
  return (path, schema, value) => {
    if (kind === 'MissionTemplate') {
      if (match(path, 'tasks')) return { render: (p) => <TaskList {...p} /> };
      if (match(path, 'tasks.*.id'))
        return {
          commitOnBlur: true,
          onCommit: (t) =>
            fx.edit((doc) => {
              const e = ops.renameTask(doc, value, t.trim());
              if (e) fx.notify(e, 'warn');
            }),
        };
      if (match(path, 'tasks.*'))
        return {
          order: ['id', 'title', 'after', 'sync', 'assign', 'repeat', 'requires', 'constraints', 'actions'],
          newValue: (k) => (k === 'sync' ? { with: [], at: ops.defaultMeetingPoint(data.inputs) } : k === 'after' ? [] : k === 'assign' ? {} : undefined),
        };
      if (match(path, 'tasks.*.after')) return { render: (p) => <TaskRefs {...p} mode="after" taskIds={taskIds} /> };
      if (match(path, 'tasks.*.sync.with')) return { render: (p) => <TaskRefs {...p} mode="sync" taskIds={taskIds} /> };
      if (match(path, 'tasks.*.assign.sameAgentAs'))
        return {
          render: (p) => (
            <RowLike fx={fx} path={path} label="sameAgentAs" desc="이 태스크를 수행할 에이전트를 지정한 태스크와 같게 한다" onRemove={p.onRemove}>
              <Select value={value} options={taskIds.filter((id) => id !== tasks[path[1]]?.id)} onChange={(v) => fx.edit((doc) => setAt(doc, path, v))} />
            </RowLike>
          ),
        };
      if (match(path, 'tasks.*.requires.*')) return { list: 'dl-caps', placeholder: 'navigate.road' };
      if (match(path, 'tasks.*.actions')) return { itemLabel: (v) => <b>{v?.action || '?'}</b> };
      if (match(path, 'tasks.*.actions.*.action')) return { list: 'dl-actions' };
      if (match(path, 'exceptions'))
        return { newValue: () => [{ do: 'escalate', target: 'operator' }], keyNote: (k) => EVENT_LABEL[k] };
      if (match(path, 'exceptions.*'))
        return { itemLabel: (v, i) => <span>{i + 1}. <b>{v?.do}</b> {DO_LABEL[v?.do] || ''} {v?.target ? `→ ${v.target}` : ''} {v?.when === 'previousFailed' ? '(앞 단계 실패 시)' : ''}</span>, newItem: () => ({ do: 'notify', target: 'operator' }) };
      if (match(path, 'exceptions.*.*.target')) return { list: 'dl-targets' };
      if (match(path, 'inputs')) return { newValue: () => ({ type: 'string', description: '' }), keyNote: (k, v) => INPUT_TYPE_LABEL[v?.type] || '' };
      if (match(path, 'inputs.*')) return { order: ['type', 'required', 'default', 'enum', 'minimum', 'maximum', 'transferMethod', 'description'], hide: value?.type === 'relayHubRef' ? [] : ['transferMethod'] };
      if (match(path, 'metadata.serviceType'))
        return {
          render: (p) => (
            <RowLike fx={fx} path={path} label="serviceType" required desc={p.schema.description}>
              <Select value={value} options={SERVICE_TYPES.map((t) => ({ value: t, label: SERVICE_TYPE_LABEL[t] }))} onChange={(v) => fx.edit((doc) => setAt(doc, path, v))} />
            </RowLike>
          ),
        };
      if (match(path, 'metadata.transferMethod') || match(path, 'inputs.*.transferMethod'))
        return {
          render: (p) => (
            <RowLike fx={fx} path={path} label="transferMethod" desc={p.schema.description} onRemove={p.onRemove}>
              <Select value={value} options={TRANSFER_METHODS.map((m) => ({ value: m, label: TRANSFER_METHOD_LABEL[m] }))} onChange={(v) => fx.edit((doc) => setAt(doc, path, v))} />
            </RowLike>
          ),
        };
    }
    if (kind === 'MissionSpec') {
      if (path.length === 0)
        return {
          order: ['apiVersion', 'kind', 'metadata', 'template', 'service', 'params', 'priority', 'deadline'],
          hide: data && 'service' in data ? ['template'] : data && 'template' in data ? ['service'] : [],
        };
      if (match(path, 'template')) return { render: (p) => <TemplatePicker {...p} /> };
      if (match(path, 'service')) return { render: (p) => <ServicePicker {...p} /> };
      if (match(path, 'params')) return { render: (p) => <ParamsForm {...p} /> };
      if (match(path, 'metadata.createdAt') || match(path, 'deadline')) return { render: (p) => <DateTimeRow {...p} /> };
    }
    if (kind === 'Route') {
      if (match(path, 'stops') || match(path, 'returnStops')) return { itemLabel: (v) => <span><b>{v?.id}</b> {v?.name}</span>, newItem: () => ({ id: '', name: '', location: { mapId: guessMap(data), x: 0, y: 0 } }) };
      if (match(path, 'odd')) return { list: 'dl-zones' };
    }
    if (kind === 'RelayHubSet') {
      if (match(path, 'hubs')) return { itemLabel: (v) => <span><b>{v?.id}</b> {v?.name} {(v?.methods || []).join(' · ')}</span>, newItem: () => ({ id: '', name: '', location: { mapId: guessMap(data), x: 0, y: 0 }, roadZone: '', sidewalkZone: '', methods: ['staffManual'], staffHours: ['08:00-20:00'] }) };
      if (match(path, 'hubs.*.roadZone') || match(path, 'hubs.*.sidewalkZone')) return { list: 'dl-zones' };
      if (match(path, 'hubs.*.operatingHours.*') || match(path, 'hubs.*.staffHours.*')) return { placeholder: '07:00-21:00' };
      if (match(path, 'hubs.*.lockers.*')) return { list: 'dl-lockers' };
    }
    if (kind === 'LockerSet') {
      if (match(path, 'lockers')) return { itemLabel: (v) => <span><b>{v?.id}</b> {v?.name}</span>, newItem: () => ({ id: '', name: '', location: { mapId: guessMap(data), x: 0, y: 0 }, stopPoint: { mapId: guessMap(data), x: 0, y: 0 }, handoverModes: ['solutionLed'], compartments: [{ size: 'S', count: 1 }] }) };
      if (match(path, 'lockers.*.zone')) return { list: 'dl-zones' };
      if (match(path, 'lockers.*.operatingHours.*')) return { placeholder: '07:00-21:00' };
    }
    return null;
  };
}

function guessMap(data) {
  const s = JSON.stringify(data || {}).match(/"mapId":"([^"]+)"/);
  return s ? s[1] : 'demo-map';
}

export function RowLike({ fx, path, label, desc, required, children, onRemove }) {
  return (
    <div class={`row ${fx.errors.has(pathKey(path)) ? 'bad' : ''}`} data-path={pathKey(path)}>
      <label class="lbl">
        {label}
        {required && <span class="req">*</span>}
        <Help text={desc} />
      </label>
      <div class="ctl">
        {children}
        <Errors fx={fx} path={path} />
      </div>
      {onRemove ? (
        <button class="ib" onClick={onRemove}>
          ✕
        </button>
      ) : (
        <span class="ib-space" />
      )}
    </div>
  );
}

// ---------- 태스크 목록 (카드) ----------
function TaskList({ fx, path, value, schema, base }) {
  const tasks = Array.isArray(value) ? value : [];
  const { schema: item, base: ib } = fx.resolve(schema.items, base);
  return (
    <div class="tasks" data-path="tasks">
      <div class="sechead">
        <h3>태스크 {tasks.length}개</h3>
        <Help text={schema.description || '태스크 하나 = 에이전트 하나가 하는 일. 선후는 after, 만남은 sync, 같은 에이전트는 assign.sameAgentAs'} />
        <span class="grow" />
        <button class="btn sm" onClick={() => fx.toggleAllTasks()}>
          {fx.openTasks.size ? '모두 접기' : '모두 펼치기'}
        </button>
        <button
          class="btn sm"
          onClick={() =>
            fx.edit((doc) => {
              const id = ops.addTask(doc, { after: fx.selectedTask || tasks[tasks.length - 1]?.id });
              fx.selectTask(id, true);
            })
          }
        >
          + 태스크
        </button>
      </div>
      <Errors fx={fx} path={path} />
      {tasks.map((t, i) => {
        const open = fx.openTasks.has(t?.id);
        const kind = agentKind(t, tasks);
        const nErr = [...fx.errors.keys()].filter((k) => k === `tasks.${i}` || k.startsWith(`tasks.${i}.`)).length;
        return (
          <div class={`task ${open ? 'open' : ''} ${fx.selectedTask === t?.id ? 'sel' : ''} ${nErr ? 'bad' : ''}`} data-path={`tasks.${i}`} id={`task-${t?.id}`}>
            <div class="taskhead" onClick={() => fx.selectTask(t?.id, !open)}>
              <span class={`dot ${kind}`} title={AGENT_LABEL[kind]} />
              <b class="mono">{t?.id}</b>
              <span class="ttl">{t?.title}</span>
              {t?.repeat && <span class="badge">↻ {String(t.repeat.count)}</span>}
              {t?.sync && <span class="badge sync">⇄ {(t.sync.with || []).join(', ')}</span>}
              {nErr > 0 && <span class="badge err">오류 {nErr}</span>}
              <span class="grow" />
              <span onClick={(e) => e.stopPropagation()}>
                <button class="ib" title="위로" disabled={i === 0} onClick={() => fx.edit((doc) => doc.getIn(['tasks'], true).items.splice(i - 1, 0, doc.getIn(['tasks'], true).items.splice(i, 1)[0]))}>
                  ↑
                </button>
                <button class="ib" title="아래로" disabled={i === tasks.length - 1} onClick={() => fx.edit((doc) => doc.getIn(['tasks'], true).items.splice(i + 1, 0, doc.getIn(['tasks'], true).items.splice(i, 1)[0]))}>
                  ↓
                </button>
                <button
                  class="ib"
                  title="태스크 지우기 (이 태스크를 가리키는 연결도 지움)"
                  onClick={() => window.confirm(`태스크 '${t?.id}'를 지울까요? 이 태스크를 가리키는 after·sync·sameAgentAs도 함께 지웁니다.`) && fx.edit((doc) => ops.deleteTask(doc, t.id))}
                >
                  ✕
                </button>
              </span>
            </div>
            {open && (
              <div class="taskbody">
                <ObjectField fx={fx} path={[...path, i]} value={t} schema={item} base={ib} hint={fx.hint([...path, i], item, t)} bare />
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}

// after, sync.with: 다른 태스크를 칩으로 켜고 끈다
function TaskRefs({ fx, path, value, label, mode, taskIds, onRemove, schema }) {
  const self = fx.data.tasks?.[path[1]]?.id;
  const on = new Set(Array.isArray(value) ? value : []);
  const toggle = (id) =>
    fx.edit((doc) => {
      let e = null;
      if (mode === 'after') e = on.has(id) ? ops.removeAfter(doc, id, self) : ops.addAfter(doc, id, self);
      else e = on.has(id) ? ops.removeSync(doc, self, id) : ops.addSync(doc, self, id, fx.data.inputs);
      if (e) fx.notify(e, 'warn');
    });
  const unknown = [...on].filter((x) => !taskIds.includes(x));
  return (
    <RowLike fx={fx} path={path} label={label} desc={(schema?.description || '') + (mode === 'sync' ? ' (양쪽 태스크에 함께 반영)' : '')} onRemove={mode === 'after' ? onRemove : undefined}>
      <div class="chips">
        {taskIds
          .filter((id) => id !== self)
          .map((id) => (
            <button class={`chip ${on.has(id) ? 'on' : ''} ${mode}`} onClick={() => toggle(id)}>
              {on.has(id) ? '✓ ' : ''}
              {id}
            </button>
          ))}
        {unknown.map((id) => (
          <span class="chip bad">{id} (없는 태스크)</span>
        ))}
      </div>
    </RowLike>
  );
}

// ---------- 주문(MissionSpec): 템플릿 직접 지정 / 엔진이 고름 ----------
function ModeSwitch({ fx, mode }) {
  const toTemplate = () =>
    fx.edit((doc) => {
      const cands = serviceCandidates(fx.data.service || {}, fx.ctx.templates);
      const first = [...cands.values()][0] || [...latestTemplates(fx.ctx.templates).values()][0];
      setAt(doc, ['service'], undefined);
      setAt(doc, ['template'], first ? { name: first.metadata.name, version: String(first.metadata.version) } : { name: '', version: '0.1.0' });
    });
  const toService = () =>
    fx.edit((doc) => {
      const t = fx.data.template || {};
      const tpl = fx.ctx.templates.get(templateKey(t.name, String(t.version)));
      setAt(doc, ['template'], undefined);
      setAt(doc, ['service'], { types: [tpl?.metadata?.serviceType || 'transfer-delivery'] });
    });
  return (
    <div class="addbar">
      <span class="muted">수행 방법:</span>
      <button class={`chip ${mode === 'template' ? 'on' : ''}`} onClick={mode === 'template' ? undefined : toTemplate}>
        템플릿 직접 지정
      </button>
      <button class={`chip ${mode === 'service' ? 'on' : ''}`} onClick={mode === 'service' ? undefined : toService}>
        엔진이 고름 (서비스 유형·환적 방식만 지정)
      </button>
    </div>
  );
}

function TemplatePicker({ fx, path, value }) {
  const ctx = fx.ctx;
  const keys = [...ctx.templates.keys()].sort();
  const cur = value ? templateKey(value.name, String(value.version)) : '';
  return (
    <>
    <ModeSwitch fx={fx} mode="template" />
    <RowLike fx={fx} path={path} label="template" required desc="이 주문이 따를 임무 템플릿(이름@버전). 고르면 아래 파라미터 칸이 템플릿 inputs에 맞춰 바뀝니다.">
      <Select
        value={cur || undefined}
        options={keys.map((k) => ({ value: k, label: `${k} — ${ctx.templates.get(k).metadata?.title || ''}` }))}
        onChange={(k) =>
          fx.edit((doc) => {
            const t = ctx.templates.get(k);
            if (!t) return;
            setAt(doc, ['template', 'name'], t.metadata.name);
            setAt(doc, ['template', 'version'], String(t.metadata.version));
          })
        }
      />
    </RowLike>
    </>
  );
}

function CheckList({ options, value, onChange }) {
  const cur = Array.isArray(value) ? value : [];
  return (
    <div class="checks">
      {options.map((o) => (
        <label class="chk">
          <input
            type="checkbox"
            checked={cur.includes(o.value)}
            onChange={(e) => onChange(e.currentTarget.checked ? options.map((x) => x.value).filter((v) => v === o.value || cur.includes(v)) : cur.filter((v) => v !== o.value))}
          />{' '}
          {o.label}
        </label>
      ))}
    </div>
  );
}

function ServicePicker({ fx, path, value }) {
  const svc = value && typeof value === 'object' ? value : {};
  const linked = (svc.types || []).includes('transfer-delivery');
  const cands = serviceCandidates(svc, fx.ctx.templates);
  return (
    <>
      <ModeSwitch fx={fx} mode="service" />
      <fieldset class={`obj ${fx.errors.has(pathKey(path)) ? 'bad' : ''}`} data-path={pathKey(path)}>
        <legend>
          service <Help text="템플릿을 엔진이 고르게 할 때. 고른 서비스 유형에 속한 템플릿(이름마다 최신 버전) 가운데 이 주문의 params로 수행할 수 있는 것에서 엔진이 고릅니다." />
        </legend>
        <Errors fx={fx} path={path} />
        <RowLike fx={fx} path={[...path, 'types']} label="types" required desc="후보 서비스 유형. 단독 배송과 연계 배송을 함께 고르면 엔진이 둘 중에서 고릅니다.">
          <CheckList
            options={SERVICE_TYPES.map((t) => ({ value: t, label: SERVICE_TYPE_LABEL[t] }))}
            value={svc.types}
            onChange={(v) =>
              fx.edit((doc) => {
                setAt(doc, [...path, 'types'], v);
                if (!v.includes('transfer-delivery')) setAt(doc, [...path, 'transferMethods'], undefined);
              })
            }
          />
        </RowLike>
        {linked && (
          <RowLike fx={fx} path={[...path, 'transferMethods']} label="transferMethods" desc="연계 배송에서 허용할 환적 방식. 하나도 고르지 않으면 전부 허용합니다.">
            <CheckList
              options={TRANSFER_METHODS.map((m) => ({ value: m, label: TRANSFER_METHOD_LABEL[m] }))}
              value={svc.transferMethods}
              onChange={(v) => fx.edit((doc) => setAt(doc, [...path, 'transferMethods'], v.length ? v : undefined))}
            />
          </RowLike>
        )}
        <div class="row">
          <label class="lbl">후보 템플릿</label>
          <div class="ctl">
            {cands.size ? (
              <ul class="cands">
                {[...cands.values()].map((t) => (
                  <li>
                    <b>{t.metadata.name}@{t.metadata.version}</b> {t.metadata.title}
                    {t.metadata.transferMethod ? <span class="muted"> · {TRANSFER_METHOD_LABEL[t.metadata.transferMethod]}</span> : null}
                  </li>
                ))}
              </ul>
            ) : (
              <span class="muted">조건에 맞는 템플릿이 없습니다</span>
            )}
          </div>
        </div>
      </fieldset>
    </>
  );
}

// 엔진이 고르는 주문의 입력: 후보 템플릿 inputs의 합집합. 이름이 같으면 먼저 나온 템플릿의 정의를 쓴다.
function mergedInputs(cands) {
  const out = {};
  for (const [name, tpl] of cands) {
    for (const [k, s] of Object.entries(tpl.inputs || {})) {
      if (!out[k]) out[k] = { spec: s, users: [] };
      out[k].users.push(name);
    }
  }
  return out;
}

// 템플릿 inputs에 맞춘 파라미터 폼
function ParamsForm(props) {
  if (props.fx.data.service) return <ServiceParamsForm {...props} />;
  return <TemplateParamsForm {...props} />;
}

function ServiceParamsForm({ fx, path, value }) {
  const params = value && typeof value === 'object' ? value : {};
  const cands = serviceCandidates(fx.data.service || {}, fx.ctx.templates);
  const merged = mergedInputs(cands);
  const all = cands.size;
  const isReq = (s) => (s.required ?? true) && !('default' in s);
  const missing = Object.entries(merged).filter(([k, m]) => isReq(m.spec) && !(k in params));
  const extra = Object.keys(params).filter((k) => !(k in merged));
  return (
    <fieldset class="obj params" data-path="params">
      <legend>
        params <span class="muted">— 후보 템플릿 {all}개의 입력을 합친 것</span>
      </legend>
      <Errors fx={fx} path={path} />
      <p class="muted">일부 후보에만 있는 입력에는 표시를 붙였습니다. 엔진이 다른 템플릿을 고르면 그 입력은 무시됩니다.</p>
      {missing.length > 0 && (
        <div class="addbar">
          <span class="muted">빠진 필수 파라미터 {missing.length}개</span>
          <button class="btn sm" onClick={() => fx.edit((doc) => missing.forEach(([k, m]) => setAt(doc, ['params', k], blankFor(m.spec, fx.ctx))))}>
            빈 칸 만들기
          </button>
        </div>
      )}
      {Object.entries(merged).map(([k, m]) => (
        <ParamField fx={fx} name={k} spec={m.users.length < all ? { ...m.spec, description: `[${m.users.join(', ')}에만 있음] ${m.spec.description || ''}` } : m.spec} value={params[k]} present={k in params} />
      ))}
      {extra.map((k) => (
        <RowLike fx={fx} path={['params', k]} label={k} onRemove={() => fx.edit((doc) => setAt(doc, ['params', k], undefined))}>
          <span class="muted">어느 후보 템플릿에도 없는 파라미터</span>
        </RowLike>
      ))}
    </fieldset>
  );
}

function TemplateParamsForm({ fx, path, value }) {
  const t = fx.data.template || {};
  const tpl = fx.ctx.templates.get(templateKey(t.name, String(t.version)));
  const params = value && typeof value === 'object' ? value : {};
  if (!tpl) {
    return (
      <fieldset class="obj" data-path="params">
        <legend>params</legend>
        <Errors fx={fx} path={path} />
        <p class="muted">템플릿을 먼저 고르세요. 작업 공간에 있는 템플릿만 고를 수 있습니다.</p>
      </fieldset>
    );
  }
  const inputs = tpl.inputs || {};
  const missing = Object.entries(inputs).filter(([k, s]) => (s.required ?? true) && !('default' in s) && !(k in params));
  const extra = Object.keys(params).filter((k) => !(k in inputs));
  return (
    <fieldset class="obj params" data-path="params">
      <legend>
        params <span class="muted">— {tpl.metadata?.title} 템플릿의 입력</span>
      </legend>
      <Errors fx={fx} path={path} />
      {missing.length > 0 && (
        <div class="addbar">
          <span class="muted">빠진 필수 파라미터 {missing.length}개</span>
          <button class="btn sm" onClick={() => fx.edit((doc) => missing.forEach(([k, s]) => setAt(doc, ['params', k], blankFor(s, fx.ctx))))}>
            빈 칸 만들기
          </button>
        </div>
      )}
      {Object.entries(inputs).map(([k, s]) => (
        <ParamField fx={fx} name={k} spec={s} value={params[k]} present={k in params} />
      ))}
      {extra.map((k) => (
        <RowLike fx={fx} path={['params', k]} label={k} onRemove={() => fx.edit((doc) => setAt(doc, ['params', k], undefined))}>
          <span class="muted">템플릿에 없는 파라미터</span>
        </RowLike>
      ))}
    </fieldset>
  );
}

function blankFor(s, ctx) {
  switch (s.type) {
    case 'location':
      return { mapId: 'demo-map', x: 0, y: 0 };
    case 'parcel':
      return { weightKg: 1, size: 'S' };
    case 'integer':
    case 'number':
      return s.minimum ?? 0;
    case 'boolean':
      return false;
    case 'routeRef':
      return [...ctx.routes.keys()][0] || '';
    case 'datetime':
      return nowIso();
    default:
      return s.enum ? s.enum[0] : '';
  }
}

export function nowIso(d = new Date()) {
  const off = -d.getTimezoneOffset();
  const pad = (n) => String(Math.floor(Math.abs(n))).padStart(2, '0');
  const local = new Date(d.getTime() + off * 60000).toISOString().slice(0, 19);
  return `${local}${off >= 0 ? '+' : '-'}${pad(off / 60)}:${pad(off % 60)}`;
}

function ParamField({ fx, name, spec, value, present }) {
  const path = ['params', name];
  const req = (spec.required ?? true) && !('default' in spec);
  const set = (v, group = true) => fx.edit((doc) => setAt(doc, path, v), group ? pathKey(path) : undefined);
  const onRemove = present && !req ? () => set(undefined, false) : undefined;
  const label = (
    <>
      {name} <span class="tbadge">{INPUT_TYPE_LABEL[spec.type] || spec.type}</span>
    </>
  );
  const desc = [spec.description, spec.default !== undefined ? `기본값: ${typeof spec.default === 'object' ? JSON.stringify(spec.default) : spec.default}` : '', spec.minimum !== undefined || spec.maximum !== undefined ? `범위: ${spec.minimum ?? ''} ~ ${spec.maximum ?? ''}` : '']
    .filter(Boolean)
    .join('\n');
  const ph = spec.default !== undefined ? `비우면 기본값 ${typeof spec.default === 'string' ? spec.default : JSON.stringify(spec.default)}` : '';
  const ctx = fx.ctx;
  let ctl;
  switch (spec.type) {
    case 'location': {
      const common = fx.resolver.resolve({ $ref: 'common.schema.json#/$defs/location' }).schema;
      return <LocationField fx={fx} path={path} value={value} schema={{ ...common, description: desc }} label={label} required={req} onRemove={onRemove} />;
    }
    case 'parcel':
      ctl = <ParcelEditor fx={fx} path={path} value={value} />;
      break;
    case 'routeRef':
      ctl = <Select value={value} options={[...ctx.routes.entries()].map(([id, r]) => ({ value: id, label: `${id} — ${r.metadata?.title || ''} (${r.shape || 'one-way'}, 정류장 ${(r.stops || []).length}곳)` }))} onChange={(v) => set(v, false)} allowEmpty={!req} />;
      break;
    case 'relayHubRef':
      ctl = (
        <Select
          value={value}
          options={[...ctx.relayHubs.values()].map((h) => ({ value: h.id, label: `${h.id} — ${h.name || ''} [${(h.methods || []).join(', ')}]${h.maxParcelSize ? ` (최대 ${h.maxParcelSize})` : ''}${h.enabled === false ? ' [폐쇄]' : ''}` }))}
          onChange={(v) => set(v, false)}
          allowEmpty={!req || spec.default !== undefined}
          emptyLabel={spec.default !== undefined ? `(비움: 엔진이 자동 선택 — ${spec.default})` : '(선택)'}
        />
      );
      break;
    case 'lockerRef':
      ctl = (
        <Select
          value={value}
          options={[...ctx.lockers.values()].map((l) => ({ value: l.id, label: `${l.id} — ${l.name || ''} (${(l.compartments || []).map((c) => `${c.size}×${c.count}`).join(' ')})${l.enabled === false ? ' [폐쇄]' : ''}` }))}
          onChange={(v) => set(v, false)}
          allowEmpty={!req || spec.default !== undefined}
          emptyLabel={spec.default !== undefined ? '(비움: 엔진이 자동 선택)' : '(선택)'}
        />
      );
      break;
    case 'transferMethod':
      ctl = <Select value={value} options={TRANSFER_METHODS.map((m) => ({ value: m, label: TRANSFER_METHOD_LABEL[m] }))} onChange={(v) => set(v, false)} allowEmpty={!req || spec.default !== undefined} />;
      break;
    case 'boolean':
      ctl = <input type="checkbox" checked={value === true} onChange={(e) => set(e.currentTarget.checked, false)} />;
      break;
    case 'datetime':
      ctl = <DateTimeInput value={value} onChange={(v) => set(v)} />;
      break;
    case 'zoneRef':
      ctl = <TextInput value={value} list="dl-zones" placeholder={ph || 'ODD 구역 id'} onCommit={(t) => set(t === '' && !req ? undefined : t)} />;
      break;
    case 'integer':
    case 'number':
      ctl = (
        <span class="numwrap">
          <TextInput value={value} className="w-num" placeholder={ph} onCommit={(t) => set(t.trim() === '' ? (req ? '' : undefined) : /^-?\d+(\.\d+)?$/.test(t.trim()) ? Number(t) : t)} />
          {(spec.minimum !== undefined || spec.maximum !== undefined) && (
            <small class="muted">
              {spec.minimum ?? ''} ~ {spec.maximum ?? ''}
            </small>
          )}
        </span>
      );
      break;
    default:
      ctl = spec.enum ? <Select value={value} options={spec.enum.map(String)} onChange={(v) => set(v, false)} allowEmpty={!req} emptyLabel={ph || '(없음)'} /> : <TextInput value={value} placeholder={ph || (spec.type === 'duration' ? '예: PT10M' : '')} onCommit={(t) => set(t === '' && !req ? undefined : t)} />;
  }
  return (
    <RowLike fx={fx} path={path} label={label} desc={desc} required={req} onRemove={onRemove}>
      {ctl}
    </RowLike>
  );
}

function ParcelEditor({ fx, path, value }) {
  const v = value && typeof value === 'object' ? value : {};
  const set = (k, val) =>
    fx.edit((doc) => {
      if (!value || typeof value !== 'object') setAt(doc, path, {});
      const n = doc.getIn(path, true);
      if (n) n.flow = true;
      setAt(doc, [...path, k], val);
    }, pathKey(path) + k);
  return (
    <div class="loc">
      <span class="loc-cell">
        <small>무게 kg</small>
        <TextInput value={v.weightKg} className="w-num" onCommit={(t) => set('weightKg', /^\d+(\.\d+)?$/.test(t) ? Number(t) : t)} />
      </span>
      <span class="loc-cell">
        <small>크기</small>
        <Select value={v.size} options={['S', 'M', 'L']} onChange={(x) => set('size', x)} />
      </span>
      <span class="loc-cell">
        <small>파손 주의</small>
        <input type="checkbox" checked={v.fragile === true} onChange={(e) => set('fragile', e.currentTarget.checked ? true : undefined)} />
      </span>
      <span class="loc-cell">
        <small>온도</small>
        <Select value={v.temperature} options={[{ value: 'ambient', label: '상온' }, { value: 'chilled', label: '냉장' }, { value: 'frozen', label: '냉동' }]} onChange={(x) => set('temperature', x)} allowEmpty emptyLabel="(상온)" />
      </span>
    </div>
  );
}

// 날짜시간: 문자열(ISO 8601, 시간대 포함)과 달력 입력을 함께
export function DateTimeInput({ value, onChange }) {
  const m = typeof value === 'string' ? value.match(/^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2})(:\d{2})?(.*)$/) : null;
  const tz = m ? m[4] || '' : nowIso().slice(19);
  return (
    <span class="dt">
      <TextInput value={value} className="mono w-dt" placeholder="2027-03-02T14:00:00+09:00" onCommit={(t) => onChange(t === '' ? undefined : t)} />
      <input
        type="datetime-local"
        class="inp"
        title="달력으로 고르기 (시간대는 기존 값 또는 이 컴퓨터 기준)"
        value={m ? `${m[1]}T${m[2]}` : ''}
        onChange={(e) => e.currentTarget.value && onChange(`${e.currentTarget.value}:00${tz || '+09:00'}`)}
      />
    </span>
  );
}

function DateTimeRow({ fx, path, value, label, required, onRemove, schema }) {
  return (
    <RowLike fx={fx} path={path} label={label} required={required} desc={schema.description} onRemove={onRemove}>
      <DateTimeInput value={value} onChange={(v) => fx.edit((doc) => setAt(doc, path, v), pathKey(path))} />
    </RowLike>
  );
}

export { NOTIFY_TARGETS, ScalarField, Field };
