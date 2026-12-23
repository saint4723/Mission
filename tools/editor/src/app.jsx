// 화면 구성: 위 도구 막대, 왼쪽 파일 목록, 가운데 편집 폼, 오른쪽 흐름 그래프·YAML·검증 결과
import { useState, useEffect, useRef } from 'preact/hooks';
import { ws, subscribe, activeFile, setActive, addFile, edit, undo, redo, closeFile, fileData, fileErrors, fileKind, fileText, isDirty, context, notify, openFolder, reopenLastFolder, recallDir, saveFile, download, replaceText, canUseFolder, KIND_DIR } from './store.js';
import { KIND_LABEL, NOTIFY_TARGETS, templateKey } from './validate.js';
import { Field, TextInput } from './form.jsx';
import { makeHints } from './hints.jsx';
import { Graph } from './graph.jsx';
import { pathKey } from './schema.js';
import { newDocText } from './newfiles.js';

const ACTIONS = ['navigate', 'followRoute', 'dwell', 'openDoor', 'closeDoor', 'load', 'unload', 'handover', 'waitFor', 'charge', 'board', 'alight'];
const RUNTIME_VARS = ['${route.odd}', '${route.stops[0]}', '${stop.dwellSec}', '${trip.index}', '${trip.departureTime}', '${vehicle.index}'];
const DIR_LABEL = { templates: '임무 템플릿', examples: '임무 명세(주문)', routes: '노선', 'relay-hubs': '중계거점', lockers: '무인보관함', '': '불러온 파일' };

function useTick() {
  const [, set] = useState(0);
  useEffect(() => subscribe((t) => set(t)), []);
}

export function App() {
  useTick();
  const f = activeFile();
  const [lastDir, setLastDir] = useState(null);
  useEffect(() => {
    if (canUseFolder) recallDir().then((d) => d && setLastDir(d.name));
    const onBefore = (e) => {
      if (ws.files.some((x) => x.source !== 'bundled' && isDirty(x))) {
        e.preventDefault();
        e.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', onBefore);
    return () => window.removeEventListener('beforeunload', onBefore);
  }, []);
  useEffect(() => {
    const onKey = (e) => {
      const cur = activeFile();
      if (!cur) return;
      const inField = /INPUT|TEXTAREA|SELECT/.test(document.activeElement?.tagName || '');
      if ((e.ctrlKey || e.metaKey) && e.key === 's') {
        e.preventDefault();
        doSave(cur);
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z' && !inField) {
        e.preventDefault();
        e.shiftKey ? redo(cur) : undo(cur);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  return (
    <div class="app">
      <Toolbar f={f} lastDir={lastDir} />
      <div class="body">
        <FileList />
        {f ? <Editor f={f} key={f.id} /> : <Welcome lastDir={lastDir} />}
      </div>
      <Toast />
    </div>
  );
}

async function doSave(f) {
  try {
    await saveFile(f);
  } catch (e) {
    if (e?.name !== 'AbortError') notify('저장하지 못했습니다: ' + e.message, 'err');
  }
}

async function guard(fn) {
  try {
    await fn();
  } catch (e) {
    if (e?.name !== 'AbortError') notify(e.message, 'err');
  }
}

function openUpload() {
  const inp = document.createElement('input');
  inp.type = 'file';
  inp.accept = '.yaml,.yml';
  inp.multiple = true;
  inp.onchange = async () => {
    for (const file of inp.files) addFile(file.name, await file.text(), 'upload');
    notify(`${inp.files.length}개 파일을 불러왔습니다.`);
  };
  inp.click();
}

function createNew(kind) {
  const ctx = context();
  const text = newDocText(kind, ctx);
  const dir = KIND_DIR[kind];
  let n = 1;
  let name;
  do name = `${dir}/new-${kind === 'MissionSpec' ? 'order' : kind === 'MissionTemplate' ? 'template' : kind === 'Route' ? 'route' : kind === 'LockerSet' ? 'lockers' : 'hubs'}${n > 1 ? '-' + n : ''}.yaml`;
  while (ws.files.some((x) => x.path === name) && ++n);
  addFile(name, text, 'new');
}

function duplicate(f) {
  const base = f.path.replace(/\.ya?ml$/, '');
  let n = 2;
  while (ws.files.some((x) => x.path === `${base}-${n}.yaml`)) n++;
  const nf = addFile(`${base}-${n}.yaml`, fileText(f), 'new');
  nf.original = f.original;
}

function Toolbar({ f, lastDir }) {
  return (
    <header class="bar">
      <b class="brand">임무 파일 저작 도구</b>
      {canUseFolder ? (
        <>
          <button class="btn" onClick={() => guard(() => openFolder())} title="Mission 저장소 폴더를 열어 파일을 바로 읽고 저장합니다">
            📂 저장소 폴더 열기
          </button>
          {lastDir && !ws.dir && (
            <button class="btn" onClick={() => guard(async () => (await reopenLastFolder()) || notify('폴더 권한을 받지 못했습니다.', 'warn'))}>
              ↺ {lastDir} 다시 열기
            </button>
          )}
        </>
      ) : (
        <span class="muted small" title="File System Access API">이 브라우저는 폴더 저장을 지원하지 않습니다 (Chrome·Edge에서 가능)</span>
      )}
      <button class="btn" onClick={openUpload}>
        파일 불러오기
      </button>
      <select
        class="btn"
        value=""
        onChange={(e) => {
          const k = e.currentTarget.value;
          e.currentTarget.value = '';
          if (k) createNew(k);
        }}
      >
        <option value="">+ 새로 만들기</option>
        {Object.entries(KIND_LABEL).map(([k, l]) => (
          <option value={k}>{l}</option>
        ))}
      </select>
      <span class="grow" />
      {ws.dir && <span class="muted small">폴더: {ws.dirName} · 스키마: {ws.schemaSource}</span>}
      {f && (
        <>
          <button class="btn" disabled={!f.history.length} onClick={() => undo(f)} title="되돌리기 (Ctrl+Z, 입력칸 밖에서)">
            ↶
          </button>
          <button class="btn" disabled={!f.future.length} onClick={() => redo(f)} title="다시 하기 (Ctrl+Shift+Z)">
            ↷
          </button>
          <button class="btn" onClick={() => download(f.path.split('/').pop(), fileText(f))} title="YAML 파일로 내려받기">
            ⬇ 내보내기
          </button>
          {ws.dir && f.source !== 'upload' && (
            <button class={`btn primary ${isDirty(f) ? '' : 'dim'}`} onClick={() => doSave(f)} title="저장소 폴더에 저장 (Ctrl+S)">
              💾 저장
            </button>
          )}
        </>
      )}
    </header>
  );
}

function FileList() {
  const groups = {};
  for (const f of ws.files) {
    const d = f.path.includes('/') ? f.path.split('/').at(-2) : '';
    (groups[d] ||= []).push(f);
  }
  const order = ['templates', 'examples', 'routes', 'relay-hubs', 'lockers', ''];
  return (
    <nav class="files">
      {!ws.dir && ws.files.some((f) => f.source === 'bundled') && <div class="note">내장 예시를 보여 주고 있습니다. 저장소 폴더를 열면 실제 파일을 편집합니다.</div>}
      {order
        .filter((d) => groups[d])
        .map((d) => (
          <div class="fgroup">
            <div class="fghead">{DIR_LABEL[d] || d}</div>
            {groups[d].map((f) => {
              const n = fileErrors(f).length;
              return (
                <div class={`fitem ${f.id === ws.activeId ? 'act' : ''}`} onClick={() => setActive(f.id)} title={f.path}>
                  <span class={`st ${n ? 'bad' : 'ok'}`}>{n ? n : '✓'}</span>
                  <span class="fname">{f.path.split('/').pop()}</span>
                  {isDirty(f) && f.source !== 'bundled' && <span class="dirty" title="저장 안 됨">●</span>}
                  {f.source === 'bundled' && isDirty(f) && <span class="dirty" title="바뀜(내보내기로 저장)">●</span>}
                </div>
              );
            })}
          </div>
        ))}
    </nav>
  );
}

function Welcome({ lastDir }) {
  return (
    <main class="welcome">
      <h2>임무 정의 파일 저작 도구</h2>
      <p>임무 템플릿, 임무 명세(주문), 노선, 중계거점, 무인보관함 파일을 폼과 흐름 그래프로 편집하고 바로 검증합니다.</p>
      <ol>
        <li>{canUseFolder ? '위의 "저장소 폴더 열기"로 Mission 저장소 폴더를 고르세요. 바로 읽고 저장합니다.' : 'Chrome이나 Edge에서 열면 저장소 폴더를 바로 열고 저장할 수 있습니다.'}</li>
        <li>또는 "파일 불러오기"로 YAML 파일을 열고, 고친 뒤 "내보내기"로 내려받으세요.</li>
        <li>왼쪽 목록에서 파일을 고르면 편집을 시작합니다.</li>
      </ol>
      {lastDir && <p class="muted">마지막으로 연 폴더: {lastDir}</p>}
    </main>
  );
}

function Toast() {
  const m = ws.message;
  const [, force] = useState(0);
  useEffect(() => {
    if (!m) return undefined;
    const t = setTimeout(() => force((x) => x + 1), 6000);
    return () => clearTimeout(t);
  }, [m?.at]);
  if (!m || Date.now() - m.at > 5900) return null;
  return (
    <div class={`toast ${m.kind}`} onClick={() => (ws.message = null, force((x) => x + 1))}>
      {m.text}
    </div>
  );
}

// ---------- 파일 하나 편집 ----------
function Editor({ f }) {
  const data = fileData(f);
  const kind = fileKind(f);
  const errs = fileErrors(f);
  const errors = new Map();
  for (const e of errs) {
    const k = pathKey(e.path);
    if (!errors.has(k)) errors.set(k, []);
    errors.get(k).push(e.msg);
  }
  const [tab, setTab] = useState(kind === 'MissionTemplate' ? 'graph' : 'yaml');
  const [selectedTask, setSelectedTask] = useState(null);
  const [openTasks, setOpenTasks] = useState(new Set());
  const [focusKey, setFocusKey] = useState(null);
  const formRef = useRef(null);

  useEffect(() => {
    if (!focusKey || !formRef.current) return;
    let k = focusKey;
    let el = null;
    while (k && !(el = formRef.current.querySelector(`[data-path="${CSS.escape(k)}"]`))) k = k.includes('.') ? k.slice(0, k.lastIndexOf('.')) : '';
    if (el) {
      el.scrollIntoView({ block: 'center', behavior: 'smooth' });
      el.classList.add('flash');
      setTimeout(() => el.classList.remove('flash'), 1400);
    }
    setFocusKey(null);
  }, [focusKey]);

  const ctx = context();
  const fx = {
    file: f,
    data: data || {},
    errors,
    ctx,
    resolve: ws.resolver.resolve,
    resolver: ws.resolver,
    notify,
    edit: (fn, group) => edit(f, fn, { group }),
    selectedTask,
    openTasks,
    selectTask: (id, open) => {
      setSelectedTask(id);
      const s = new Set(openTasks);
      if (open) s.add(id);
      else s.delete(id);
      setOpenTasks(s);
      if (open) {
        const i = (data?.tasks || []).findIndex((t) => t?.id === id);
        if (i >= 0) setTimeout(() => setFocusKey(`tasks.${i}`), 30);
      }
    },
    toggleAllTasks: () => setOpenTasks(openTasks.size ? new Set() : new Set((data?.tasks || []).map((t) => t?.id))),
    exprContext: (path) => kind === 'MissionTemplate' && ['tasks', 'replicas', 'exceptions'].includes(path[0]),
  };
  fx.hint = makeHints(kind, data, fx);

  const goto = (path) => {
    if (path[0] === 'tasks' && typeof path[1] === 'number') {
      const id = data?.tasks?.[path[1]]?.id;
      if (id && !openTasks.has(id)) setOpenTasks(new Set([...openTasks, id]));
      if (id) setSelectedTask(id);
    }
    setTimeout(() => setFocusKey(pathKey(path)), 30);
  };

  const schemaName = kind && ws.validator.schemas[{ MissionTemplate: 'mission-template.schema.json', MissionSpec: 'mission-spec.schema.json', Route: 'route.schema.json', RelayHubSet: 'relay-hubs.schema.json', LockerSet: 'lockers.schema.json' }[kind]];
  const tabs = [kind === 'MissionTemplate' && ['graph', '흐름 그래프'], ['yaml', 'YAML'], ['errors', `검증 ${errs.length ? `(${errs.length})` : '✓'}`]].filter(Boolean);
  const curTab = tabs.some((t) => t[0] === tab) ? tab : tabs[0][0];

  return (
    <main class="editor">
      <div class="fhead">
        <span class="kind">{KIND_LABEL[kind] || '알 수 없는 종류'}</span>
        {f.source === 'new' || f.source === 'bundled' ? (
          <TextInput
            value={f.path}
            commitOnBlur
            className="mono w-path"
            title="저장할 경로 (저장소 폴더 기준)"
            onCommit={(t) => {
              f.path = t.trim();
              notify(`저장 경로를 ${f.path}(으)로 바꿨습니다.`);
            }}
          />
        ) : (
          <span class="mono">{f.path}</span>
        )}
        <span class={`vstate ${errs.length ? 'bad' : 'ok'}`} onClick={() => setTab('errors')}>
          {errs.length ? `오류 ${errs.length}개` : '검증 통과'}
        </span>
        <span class="grow" />
        <button class="btn sm" onClick={() => duplicate(f)} title="이 파일을 복제해 새 파일로 (예: 주문 하나를 바탕으로 다른 주문)">
          복제
        </button>
        <button class="btn sm" onClick={() => (!isDirty(f) || f.source === 'bundled' || window.confirm('저장하지 않은 변경이 있습니다. 닫을까요?')) && closeFile(f)}>
          닫기
        </button>
      </div>
      <div class="panes">
        <section class="form" ref={formRef}>
          {f.doc.errors.length ? (
            <div class="pad">
              <p class="ferr">YAML 문법 오류가 있어 폼을 보여 줄 수 없습니다. 오른쪽 YAML 칸에서 고치세요.</p>
              {errs.map((e) => (
                <div class="ferr">⚠ {e.msg}</div>
              ))}
            </div>
          ) : schemaName ? (
            <>
              <Field fx={fx} path={[]} value={data} schema={schemaName} base={schemaName} label="" bare />
              <Datalists fx={fx} kind={kind} />
            </>
          ) : (
            <p class="pad muted">kind가 MissionTemplate, MissionSpec, Route, RelayHubSet, LockerSet 중 하나가 아니어서 폼을 만들 수 없습니다. YAML 칸에서 확인하세요.</p>
          )}
        </section>
        <section class="side">
          <div class="tabs">
            {tabs.map(([k, l]) => (
              <button class={`tab ${curTab === k ? 'on' : ''} ${k === 'errors' && errs.length ? 'bad' : ''}`} onClick={() => setTab(k)}>
                {l}
              </button>
            ))}
          </div>
          {curTab === 'graph' && <Graph fx={fx} />}
          {curTab === 'yaml' && <YamlPane f={f} />}
          {curTab === 'errors' && <ErrorList errs={errs} goto={goto} />}
        </section>
      </div>
    </main>
  );
}

function ErrorList({ errs, goto }) {
  if (!errs.length) return <p class="pad ok">검증을 통과했습니다. tools/validate.py와 같은 규칙입니다.</p>;
  return (
    <ul class="errlist">
      {errs.map((e) => (
        <li onClick={() => goto(e.path)}>
          <code>{pathKey(e.path) || '(전체)'}</code>
          <span>{e.msg}</span>
        </li>
      ))}
    </ul>
  );
}

function YamlPane({ f }) {
  const text = fileText(f);
  const [draft, setDraft] = useState(null);
  const [err, setErr] = useState(null);
  const timer = useRef(null);
  const onInput = (e) => {
    const t = e.currentTarget.value;
    setDraft(t);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      const es = replaceText(f, t);
      setErr(es.length ? es.map((x) => x.msg).join('\n') : null);
      if (!es.length) setDraft(null);
    }, 500);
  };
  return (
    <div class="yamlpane">
      {err && <div class="ferr pad">⚠ {err}</div>}
      <textarea class="yaml mono" spellcheck={false} value={draft ?? text} onInput={onInput} onBlur={() => !err && setDraft(null)} />
    </div>
  );
}

function Datalists({ fx, kind }) {
  const ctx = fx.ctx;
  const caps = new Set();
  for (const t of ctx.templates.values()) for (const task of t.tasks || []) for (const r of task.requires || []) caps.add(r);
  const exprs = [...Object.keys(fx.data.inputs || {}).map((k) => `\${inputs.${k}}`), ...RUNTIME_VARS, ...(fx.data.tasks || []).map((t) => `\${tasks.${t?.id}.agent}`)];
  const maps = new Set(JSON.stringify(ws.files.map(fileData)).match(/"mapId":"[^"]+"/g)?.map((s) => s.slice(9, -1)) || []);
  return (
    <>
      <datalist id="dl-expr">{exprs.map((x) => <option value={x} />)}</datalist>
      <datalist id="dl-caps">{[...caps].sort().map((x) => <option value={x} />)}</datalist>
      <datalist id="dl-actions">{ACTIONS.map((x) => <option value={x} />)}</datalist>
      <datalist id="dl-targets">{[...NOTIFY_TARGETS, ...(fx.data.tasks || []).map((t) => t?.id)].map((x) => <option value={x} />)}</datalist>
      <datalist id="dl-zones">{[...ctx.zones].map((x) => <option value={x} />)}</datalist>
      <datalist id="dl-lockers">{[...ctx.lockers.keys()].map((x) => <option value={x} />)}</datalist>
      <datalist id="dl-maps">{[...maps].map((x) => <option value={x} />)}</datalist>
    </>
  );
}

export { templateKey };
