// 화면 뼈대: 위 막대(열기·새로 만들기·저장), 왼쪽 파일 목록, 가운데 편집 화면, 아래 검증·YAML
import { useState, useEffect, useReducer } from 'preact/hooks';
import { state, subscribe, activeFile, setActive, addDoc, loadFiles, isDirty, notify, undo, redo, replaceText, closeFile, renamePath, setBackend, setSchemas, context } from './store.js';
import { GROUPS, groupOf, titleOf, viewOf, suggestPath } from './kinds.js';
import { parseYaml } from './yamlio.js';
import { server, canUseFolder, openFolder, download, pickLocalFiles } from './backend.js';
import { GitHubDialog } from './ghconnect.jsx';
import { rememberedDir } from './savedir.js';
import { SaveDirButton } from './savedirui.jsx';
import { save, saveAll } from './save.js';
import { newRoute, newPbvPlan, newFleet, newService as newServiceDoc, newAssignment, newOddSet } from './newdocs.js';
import { latestTemplate } from './validate.js';
import { RouteEditor, SpecEditor } from './pbv.jsx';
import { FleetEditor, FleetScreen } from './fleet.jsx';
import { ServiceWizard, TYPE_INFO, serviceStatus } from './wizard.jsx';
import { ServicesHome, NewServiceDialog } from './home.jsx';
import { OddEditor } from './odd.jsx';
import { Select } from './form.jsx';
import { RelayEditor } from './relay.jsx';
import { AssignmentEditor } from './assignment.jsx';
import { SharedIds } from './shared.jsx';
import { IssueList } from './common.jsx';
import { GenerateDialog } from './generate.jsx';

const TABS = [
  ['services', '서비스'],
  ['routes', '노선'],
  ['fleet', '차량·로봇'],
  ['odd', 'ODD'],
  ['relay', '중계거점'],
  ['assign', '배정표'],
  ['files', '파일'],
];

const DOC_TABS = { Fleet: 'fleet', OddZoneSet: 'odd', Assignment: 'assign' };

export function App() {
  const [, setTick] = useState(0);
  useEffect(() => {
    const off = subscribe(() => setTick((x) => x + 1));
    setTick((x) => x + 1); // 구독 전에 바뀐 것 반영
    return off;
  }, []);
  const [showGen, setShowGen] = useState(false);
  const [showNew, setShowNew] = useState(false);
  const [showGh, setShowGh] = useState(false);
  useEffect(() => {
    rememberedDir().then((d) => d && state.backend?.type === 'bundled' && setBackend({ ...state.backend, saveDir: d.name }));
  }, [state.backend?.type]);
  const [tab, setTab] = useState('services');
  const [wiz, setWiz] = useState(null); // { path, step }
  const [routeId, setRouteId] = useState(null);
  const [picked, setPicked] = useState({}); // { path }: 차량·ODD·배정표 화면에서 열 파일, { site }: 차량 화면에서 고칠 거점

  useEffect(() => {
    const onKey = (e) => {
      if (!(e.ctrlKey || e.metaKey)) return;
      if (e.target.matches('input, textarea, select') && e.key !== 's') return;
      if (e.key === 'z' && !e.shiftKey) (e.preventDefault(), undo());
      else if ((e.key === 'z' && e.shiftKey) || e.key === 'y') (e.preventDefault(), redo());
      else if (e.key === 's') (e.preventDefault(), saveAll());
    };
    window.addEventListener('keydown', onKey);
    const onLeave = (e) => {
      if (state.files.some(isDirty)) e.preventDefault();
    };
    window.addEventListener('beforeunload', onLeave);
    return () => (window.removeEventListener('keydown', onKey), window.removeEventListener('beforeunload', onLeave));
  }, []);

  const b = state.backend || { type: 'bundled' };
  const dirty = state.files.filter(isDirty);
  const openWizard = (path, step = 0) => {
    setActive(path);
    setWiz({ path, step: step < 0 ? 4 : step });
    setTab('services');
  };
  // 서비스 설정에서 차고지·로봇 거점을 고치러 간다
  const openSite = (id) => {
    setPicked({ site: id });
    setTab('fleet');
  };
  const openRoute = (id) => {
    const f = state.files.find((x) => x.doc?.kind === 'Route' && x.doc.metadata?.id === id);
    if (f) setActive(f.path);
    setRouteId(id);
    setTab('routes');
  };
  // 주소의 #open=YAML/services/x.yaml: 관제 화면이 고칠 파일을 바로 연다
  const loaded = state.files.length > 0;
  useEffect(() => {
    const open = async () => {
      const want = new URLSearchParams(location.hash.slice(1)).get('open');
      if (!want) return;
      history.replaceState(null, '', location.pathname + location.search);
      try {
        // 열어 둔 동안 다른 곳에서 바뀌었을 수 있다
        if (state.backend?.type === 'server' && !state.files.some(isDirty)) loadFiles(await server.list(), { replace: true });
      } catch (e) {
        notify(`파일을 다시 읽지 못했습니다: ${e.message}`, 'error');
      }
      // 저장 폴더가 YAML 폴더 자체이면 경로 앞에 YAML/이 없다
      const f = state.files.find((x) => x.path === want) || state.files.find((x) => want === `YAML/${x.path}`);
      if (!f) return notify(`${want} 파일이 이 에디터가 연 폴더에 없습니다`, 'error');
      openFile(f);
    };
    if (loaded) open();
    window.addEventListener('hashchange', open);
    return () => window.removeEventListener('hashchange', open);
  }, [loaded]);
  const openFile = (f) => {
    const kind = f.errors.length ? null : f.doc?.kind;
    if (kind === 'ServiceConfig' && TYPE_INFO[f.doc.serviceType]) openWizard(f.path, serviceStatus(f).checks.findIndex((c) => !c.ok));
    else if (kind === 'Route') openRoute(f.doc.metadata?.id);
    else if (kind === 'RelayHubSet' || kind === 'LockerSet' || kind === 'InfraSet') setTab('relay');
    else if (DOC_TABS[kind]) {
      setActive(f.path);
      setPicked({ path: f.path });
      setTab(DOC_TABS[kind]);
    } else showFile(f.path);
  };
  const newService = (type, routeFor) => {
    const ctx = context();
    const taken = new Set(state.files.map((f) => f.doc?.metadata?.id).filter(Boolean));
    const routeIdFor = routeFor || [...ctx.registry.routes.keys()][0];
    const path = addDoc(newServiceDoc(taken, type, { routeId: routeIdFor, zones: new Set(ctx.registry.zones.keys()) }), `# ${TYPE_INFO[type].long} (서비스 에디터에서 만듦)`);
    setShowNew(false);
    openWizard(path, 0);
  };
  // 저장한 서비스를 플랫폼의 시뮬레이션 화면에서 돌려 본다. 서비스를 고치는 중이면 그 서비스를 고른 채로 연다
  const simulate = async () => {
    if (state.files.some(isDirty)) await saveAll();
    if (state.files.some(isDirty)) return; // 저장하지 못한 까닭은 이미 알렸다
    const id = tab === 'services' && wiz ? state.files.find((f) => f.path === wiz.path)?.doc?.metadata?.id : null;
    window.open(`${b.platformUrl}/simulation.html#run=${encodeURIComponent(id || '')}`, 'mission-simulation');
  };
  const showFile = (path) => {
    setActive(path);
    setTab('files');
  };

  return (
    <div class="app">
      <header class="top">
        <h1>서비스 에디터</h1>
        <SaveDirButton onGitHub={() => setShowGh(true)} />
        <nav class="tabs" aria-label="메뉴">
          {TABS.map(([k, l]) => (
            <button class={tab === k ? 'on' : ''} aria-current={tab === k ? 'page' : undefined} onClick={() => (setTab(k), setPicked({}), k === 'services' && setWiz(null))}>
              {l}
            </button>
          ))}
        </nav>
        <span class="grow" />
        <span class={`mode mode-${b.type}`} title={modeHelp(b)}>
          {modeLabel(b)}
        </span>
        {b.type !== 'server' && (
          <button class={b.type === 'github' ? 'on' : ''} onClick={() => setShowGh(true)} title="어느 PC에서든 GitHub 저장소의 파일을 불러와 고치고 바로 저장합니다">
            {b.type === 'github' ? 'GitHub' : 'GitHub 연결'}
          </button>
        )}
        {b.type !== 'server' && b.type !== 'github' && canUseFolder() && (
          <button onClick={doOpenFolder} title="내 컴퓨터의 저장소 폴더에 있는 파일을 불러와 고치고, 그 폴더에 저장합니다">
            저장소 폴더 열기
          </button>
        )}
        <button onClick={doImport}>파일 가져오기</button>
        {b.canGenerate && (
          <button onClick={() => setShowGen(true)} title="PBV 노선 서비스만 서술로 만들 수 있습니다">
            서술로 만들기
          </button>
        )}
        {b.type === 'server' && b.platformUrl && (
          <button onClick={simulate} title="저장된 설정으로 시뮬레이션을 처음부터 돌립니다. 플랫폼 서버가 켜져 있어야 하고, 서비스 관제의 운행은 바뀌지 않습니다">
            {dirty.length ? '저장하고 시뮬레이션' : '시뮬레이션'}
          </button>
        )}
        <button class="accent" disabled={!dirty.length || b.busy} onClick={() => saveAll()} title={(b.type === 'github' ? 'GitHub에 커밋:\n' : '') + dirty.map((f) => f.path).join('\n')}>
          {b.busy ? '저장 중…' : b.type === 'bundled' && !canUseFolder() ? '내려받기' : '저장'}
          {dirty.length ? ` (${dirty.length})` : ''}
        </button>
      </header>
      <div class="body">
        {tab === 'services' &&
          (wiz ? (
            <ServiceWizard path={wiz.path} step={wiz.step} setStep={(s) => setWiz({ ...wiz, step: s })} onClose={() => setWiz(null)} onOpenRoute={openRoute} onOpenRelay={() => setTab('relay')} onOpenSite={openSite} onShowFile={showFile} />
          ) : (
            <ServicesHome onOpen={openWizard} onNew={() => setShowNew(true)} onOpenRoute={openRoute} />
          ))}
        {tab === 'routes' && <RoutesScreen routeId={routeId} setRouteId={setRouteId} onOpenService={(p) => openWizard(p, 0)} onNewService={(rid) => newService('pbv-route', rid)} />}
        {tab === 'fleet' && <FleetScreen open={picked} onBack={picked.site && wiz ? () => setTab('services') : null} key={picked.path || picked.site} />}
        {tab === 'odd' && <DocScreen picked={picked} kind="OddZoneSet" label="ODD 구역 정의" make={(taken) => newOddSet(taken)} render={(f) => <OddEditor file={f} key={f.path} />} />}
        {tab === 'relay' && (
          <div class="screen">
            {state.files.filter((f) => ['RelayHubSet', 'LockerSet', 'InfraSet'].includes(f.doc?.kind) && f.issues.some((i) => i.shared)).slice(0, 1).map((f) => (
              <SharedIds file={f} />
            ))}
            <div class="screen-body">
              <RelayEditor onOpenSite={openSite} />
            </div>
          </div>
        )}
        {tab === 'assign' && <DocScreen picked={picked} kind="Assignment" label="할당" make={(taken) => newAssignment(taken)} render={(f) => <AssignmentEditor file={f} key={f.path} onOpenService={(p) => openWizard(p, 3)} />} />}
        {tab === 'files' && <FilesScreen onOpenService={(p) => openWizard(p, 0)} onOpenRelay={() => setTab('relay')} />}
      </div>
      {state.notice && <Notice n={state.notice} />}
      {showGh && <GitHubDialog onClose={() => setShowGh(false)} />}
      {showGen && <GenerateDialog onClose={() => setShowGen(false)} onCreated={(p) => (setShowGen(false), openWizard(p, 0))} />}
      {showNew && <NewServiceDialog onClose={() => setShowNew(false)} onPick={(t) => newService(t)} />}
    </div>
  );
}

// 한 종류의 문서를 고르는 화면 (파일이 여러 개면 위에서 고른다)
function DocScreen({ picked, kind, label, make, render }) {
  const files = state.files.filter((f) => f.doc?.kind === kind);
  const [pick, setPick] = useState(picked.path);
  useEffect(() => setPick(picked.path), [picked]);
  const f = files.find((x) => x.path === pick) || files[0];
  const create = () => {
    const path = addDoc(make(new Set(state.files.map((x) => x.doc?.metadata?.id).filter(Boolean))), `# ${label} (서비스 에디터에서 만듦)`);
    setPick(path);
  };
  return (
    <div class="screen">
      <div class="screen-bar">
        {files.length > 1 && <Select value={f.path} options={files.map((x) => [x.path, titleOf(x.doc, x.path)])} onChange={setPick} />}
        {f && files.length === 1 && <b>{titleOf(f.doc, f.path)}</b>}
        {f && <IssueBadge f={f} />}
        <span class="grow" />
        <button class="small" onClick={create}>
          + 새 {label} 파일
        </button>
      </div>
      {f && f.doc && !f.errors.length && <SharedIds file={f} onOpen={setPick} />}
      <div class="screen-body">{f ? f.doc && !f.errors.length ? render(f) : <div class="pad err">YAML을 읽지 못했습니다. ‘파일’ 메뉴에서 고치세요.</div> : <div class="pad">{label} 파일이 없습니다. 오른쪽 위 버튼으로 만드세요.</div>}</div>
    </div>
  );
}

function IssueBadge({ f }) {
  return f.issues.length ? <span class="status bad" title={f.issues.map((i) => i.msg).join('\n')}>확인 필요 {f.issues.length}건</span> : <span class="status ok">검증 통과</span>;
}

function RoutesScreen({ routeId, setRouteId, onOpenService, onNewService }) {
  const files = state.files.filter((f) => f.doc?.kind === 'Route');
  const f = files.find((x) => x.doc.metadata?.id === routeId) || files[0];
  const create = () => {
    const r = newRoute(new Set(state.files.map((x) => x.doc?.metadata?.id).filter(Boolean)));
    addDoc(r, '# PBV 노선 (서비스 에디터에서 만듦)');
    setRouteId(r.metadata.id);
  };
  return (
    <div class="screen">
      <div class="screen-bar">
        <span class="muted">노선</span>
        {f && <Select value={f.doc.metadata?.id} options={files.map((x) => [x.doc.metadata?.id, titleOf(x.doc, x.path)])} onChange={setRouteId} />}
        {f && <IssueBadge f={f} />}
        <span class="grow" />
        <button class="small" onClick={create}>
          + 새 노선
        </button>
      </div>
      <div class="screen-body">{f ? <RouteEditor file={f} key={f.path} onOpenService={onOpenService} onNewService={onNewService} /> : <div class="pad">노선이 없습니다. ‘+ 새 노선’을 누르고 지도에서 정류장을 찍으세요.</div>}</div>
    </div>
  );
}

// 파일 화면: 저장소 파일을 직접 보고 고친다 (YAML, 검증 결과, 경로)
function FilesScreen({ onOpenService, onOpenRelay }) {
  const [panel, setPanel] = useState('issues'); // issues | yaml | null
  const f = activeFile();
  return (
    <>
      <aside class="side">
        {GROUPS.map((g) => {
          const files = state.files.filter((x) => groupOf(x.doc) === g.id);
          if (g.id === 'other' && !files.length) return null;
          return (
            <div class="group">
              <div class="group-title" title={g.hint}>
                {g.label}
              </div>
              {files.map((x) => (
                <div class={`file${x.path === state.active ? ' on' : ''}`} onClick={() => setActive(x.path)} title={x.path}>
                  <span class="file-kind">{kindTag(x.doc)}</span>
                  <span class="file-name">{titleOf(x.doc, x.path)}</span>
                  {isDirty(x) && <span class="dot dirty" title="저장 안 됨" />}
                  {x.issues.length > 0 && <span class="dot bad" title={`검증 오류 ${x.issues.length}건`} />}
                </div>
              ))}
              {!files.length && <div class="muted small">없음</div>}
            </div>
          );
        })}
      </aside>
      <main class="main">
        {f ? (
          <>
            <div class="file-bar">
              <PathEdit f={f} />
              <span class="grow" />
              <NewMenu />
              <button class="small" onClick={undo} disabled={!f.history.length} title="Ctrl+Z">
                되돌리기
              </button>
              <button class="small" onClick={redo} disabled={!f.future.length} title="Ctrl+Shift+Z">
                다시
              </button>
              <button class="small" disabled={!isDirty(f)} onClick={() => save(f)}>
                이 파일 저장
              </button>
              <button class="small" onClick={() => download(f.path, f.text)}>
                내려받기
              </button>
              <button class="small" onClick={() => (!isDirty(f) || confirm('저장하지 않은 내용이 있습니다. 닫을까요?')) && closeFile(f.path)}>
                닫기
              </button>
            </div>
            <div class="editor-area">{f.doc && !f.errors.length ? <Editor f={f} onOpenService={onOpenService} onOpenRelay={onOpenRelay} /> : <div class="pad err">YAML을 읽지 못했습니다. 아래 YAML 탭에서 고치세요.</div>}</div>
            <div class={`panel${panel ? ' open' : ''}`}>
              <div class="panel-tabs">
                <button class={panel === 'issues' ? 'on' : ''} onClick={() => setPanel(panel === 'issues' ? null : 'issues')}>
                  검증 {f.issues.length ? `(${f.issues.length})` : '✓'}
                </button>
                <button class={panel === 'yaml' ? 'on' : ''} onClick={() => setPanel(panel === 'yaml' ? null : 'yaml')}>
                  YAML
                </button>
              </div>
              {panel === 'issues' && <IssueList file={f} />}
              {panel === 'yaml' && <YamlPanel f={f} />}
            </div>
          </>
        ) : (
          <Welcome />
        )}
      </main>
    </>
  );
}

function Editor({ f, onOpenService, onOpenRelay }) {
  switch (viewOf(f.doc)) {
    case 'route':
      return <RouteEditor file={f} key={f.path} />;
    case 'spec':
      return <SpecEditor file={f} key={f.path} />;
    case 'fleet':
      return <FleetEditor files={[f]} key={f.path} />;
    case 'service':
      return TYPE_INFO[f.doc.serviceType] ? (
        <div class="pad">
          <p>
            {TYPE_INFO[f.doc.serviceType].long} 설정은 ‘서비스’ 화면에서 단계별로 고칩니다. 여기서는 아래 YAML 탭으로 직접 고칠 수 있습니다.
          </p>
          <button class="accent" onClick={() => onOpenService(f.path)}>
            단계별 설정 열기
          </button>
        </div>
      ) : (
        <Raw f={f} />
      );
    case 'odd':
      return <OddEditor file={f} key={f.path} />;
    case 'relay':
      return (
        <div class="pad">
          <p>중계거점과 무인보관함은 ‘중계거점’ 화면의 지도에서 함께 고칩니다. 여기서는 아래 YAML 탭으로 직접 고칠 수 있습니다.</p>
          <button class="accent" onClick={onOpenRelay}>
            중계거점 화면 열기
          </button>
        </div>
      );
    case 'assignment':
      return <AssignmentEditor file={f} key={f.path} />;
    default:
      return <Raw f={f} />;
  }
}

function Raw({ f }) {
  return (
    <div class="pad">
      <p class="muted">이 문서 종류는 이 에디터에서 폼으로 고치지 않습니다. 템플릿은 저작 도구(tools/editor)에서 고칩니다.</p>
      <pre class="yaml">{f.text}</pre>
    </div>
  );
}

function YamlPanel({ f }) {
  const [text, setText] = useState(f.text);
  useEffect(() => setText(f.text), [f.text, f.path]);
  return (
    <div class="yaml-panel">
      <textarea class="mono" value={text} onInput={(e) => setText(e.currentTarget.value)} spellcheck={false} />
      <div class="yaml-btns">
        <button disabled={text === f.text} onClick={() => replaceText(text)}>
          YAML 적용
        </button>
        <button disabled={text === f.text} onClick={() => setText(f.text)}>
          취소
        </button>
        <button onClick={() => navigator.clipboard?.writeText(f.text).then(() => notify('YAML을 복사했습니다', 'ok'))}>복사</button>
      </div>
    </div>
  );
}

function PathEdit({ f }) {
  const [v, setV] = useState(f.path);
  useEffect(() => setV(f.path), [f.path]);
  return (
    <input
      class="path mono"
      value={v}
      title="저장할 경로 (저장소 폴더 기준)"
      onInput={(e) => setV(e.currentTarget.value)}
      onBlur={() => v !== f.path && (/^[\w.-]+\/[\w.-]+\.ya?ml$/.test(v) ? renamePath(f.path, v) || setV(f.path) : (notify('경로는 폴더/파일.yaml 형식이어야 합니다', 'error'), setV(f.path)))}
    />
  );
}

function NewMenu() {
  const [open, setOpen] = useState(false);
  const taken = () => new Set(state.files.map((f) => f.doc?.metadata?.id).filter(Boolean));
  const items = [
    ['PBV 노선 (지도)', () => addDoc(newRoute(taken()), '# PBV 노선 (서비스 에디터에서 만듦)')],
    [
      'PBV 운행 계획 (1회성 주문)',
      () => {
        const ctx = context();
        const tpl = latestTemplate(ctx, 'pbv-fixed-route');
        addDoc(newPbvPlan(taken(), tpl?.metadata.version, [...ctx.routes.keys()][0]), '# PBV 운행 계획 (서비스 에디터에서 만듦)');
      },
    ],
    ['ODD 구역 정의', () => addDoc(newOddSet(taken()), '# ODD 구역 정의 (서비스 에디터에서 만듦)')],
    ['차량·로봇 등록', () => addDoc(newFleet(taken()), '# 차량·로봇 등록 (서비스 에디터에서 만듦)')],
    ['할당', () => addDoc(newAssignment(taken()), '# 할당 (서비스 에디터에서 만듦)')],
  ];
  return (
    <div class="menu" onMouseLeave={() => setOpen(false)}>
      <button onClick={() => setOpen(!open)}>새로 만들기 ▾</button>
      {open && (
        <div class="menu-list">
          {items.map(([l, fn]) => (
            <button onClick={() => (fn(), setOpen(false))}>{l}</button>
          ))}
        </div>
      )}
    </div>
  );
}

function Welcome() {
  const b = state.backend || { type: 'bundled' };
  return (
    <div class="welcome">
      <h2>파일</h2>
      <p>저장소 파일을 직접 보고 고치는 화면입니다. 왼쪽 목록에서 파일을 고르면 YAML과 검증 결과를 볼 수 있습니다. 평소 설정은 위의 ‘서비스’, ‘노선’, ‘차량·로봇’, ‘ODD’, ‘중계거점’, ‘배정표’ 메뉴에서 합니다.</p>
      <p class="muted">{modeHelp(b)}</p>
      <NewMenu />
    </div>
  );
}

function Notice({ n }) {
  const [, force] = useReducer((x) => x + 1, 0);
  useEffect(() => {
    const t = setTimeout(() => {
      if (state.notice === n) state.notice = null;
      force();
    }, n.kind === 'error' ? 8000 : 3500);
    return () => clearTimeout(t);
  }, [n]);
  return state.notice === n ? <div class={`notice ${n.kind}`}>{n.text}</div> : null;
}

function kindTag(doc) {
  switch (doc?.kind) {
    case 'Route':
      return '노선';
    case 'MissionSpec':
      return '계획';
    case 'ServiceConfig':
      return TYPE_INFO[doc.serviceType]?.label || '서비스';
    case 'OddZoneSet':
      return 'ODD';
    case 'RelayHubSet':
      return '거점';
    case 'LockerSet':
      return '보관함';
    case 'InfraSet':
      return '인프라';
    case 'Fleet':
      return '등록';
    case 'Assignment':
      return '할당';
    case 'MissionTemplate':
      return '템플릿';
    default:
      return doc?.kind || '?';
  }
}

function modeLabel(b) {
  if (b.type === 'server') return `로컬 서버 · ${b.repoName || '저장소'}`;
  if (b.type === 'folder') return `폴더 · ${b.name}`;
  if (b.type === 'github') return `GitHub · ${b.conn.repo.split('/').pop()} · ${b.conn.branch}`;
  return '브라우저 단독 (예시 파일)';
}
function modeHelp(b) {
  if (b.type === 'server') return `저장소 폴더 ${b.repo || ''}에 바로 저장합니다.${b.canGenerate ? ' ‘서술로 만들기’로 노선과 PBV 노선 서비스 초안을 만들 수 있습니다.' : ' 서술로 만들기를 쓰려면 Claude API 인증이 필요합니다.'}`;
  if (b.type === 'folder') return '고른 저장소 폴더에 바로 저장합니다. 서술로 만들기는 로컬 서버로 실행할 때만 쓸 수 있습니다.';
  if (b.type === 'github') return `GitHub ${b.conn.repo}의 ${b.conn.branch} 브랜치에서 불러왔고, 저장하면 바로 커밋합니다. 다른 PC에서 올린 내용은 ‘GitHub’ 메뉴의 ‘최신 불러오기’로 받습니다.`;
  if (canUseFolder()) return `저장소의 예시 파일을 불러왔습니다. 저장하면 ${b.saveDir ? `고른 폴더(${b.saveDir})` : '처음 한 번 고르는 저장소 폴더(예: C:\\work\\Mission)'}의 제 경로에 들어갑니다. ‘GitHub 연결’을 하면 어느 PC에서든 저장소에 바로 저장할 수 있습니다.`;
  return '저장소의 예시 파일을 불러왔습니다. 저장은 내려받기로 합니다. ‘GitHub 연결’을 하면 어느 PC에서든 저장소에 바로 저장할 수 있습니다. Chrome·Edge에서는 ‘저장소 폴더 열기’로 내 컴퓨터의 저장소에 바로 저장할 수 있고, 서술로 만들기는 로컬 서버로 실행할 때만 쓸 수 있습니다.';
}

async function doOpenFolder() {
  if (state.files.some(isDirty) && !confirm('저장하지 않은 내용이 있습니다. 폴더를 열면 지금 목록을 바꿉니다. 계속할까요?')) return;
  try {
    const r = await openFolder();
    if (r.schemas) setSchemas(r.schemas);
    setBackend({ type: 'folder', name: r.name, dir: r.dir });
    loadFiles(r.files, { replace: true });
    notify(`${r.name} 폴더에서 파일 ${r.files.length}개를 열었습니다`, 'ok');
  } catch (e) {
    if (e.name !== 'AbortError') notify(`폴더를 열지 못했습니다: ${e.message}`, 'error');
  }
}

async function doImport() {
  const picked = await pickLocalFiles();
  const list = [];
  for (const { name, text } of picked) {
    const doc = parseYaml(text).doc;
    list.push({ path: doc ? suggestPath(doc).replace(/[^/]+$/, name) : `examples/${name}`, text });
  }
  if (list.length) {
    loadFiles(list);
    for (const x of list) {
      const f = state.files.find((y) => y.path === x.path);
      if (f) f.isNew = true;
    }
    setActive(list[0].path);
  }
}
