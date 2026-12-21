// 화면 뼈대: 위 막대(열기·새로 만들기·저장), 왼쪽 파일 목록, 가운데 편집 화면, 아래 검증·YAML
import { useState, useEffect, useReducer } from 'preact/hooks';
import { state, subscribe, activeFile, setActive, addDoc, loadFiles, isDirty, markSaved, notify, undo, redo, replaceText, closeFile, renamePath, setBackend, setSchemas, context } from './store.js';
import { GROUPS, groupOf, titleOf, viewOf, suggestPath } from './kinds.js';
import { parseYaml } from './yamlio.js';
import { server, canUseFolder, openFolder, saveToFolder, download, pickLocalFiles } from './backend.js';
import { newRoute, newPbvPlan, newFleet, newService, newAssignment } from './newdocs.js';
import { latestTemplate } from './validate.js';
import { RouteEditor, SpecEditor } from './pbv.jsx';
import { FleetEditor } from './fleet.jsx';
import { ServiceEditor } from './service.jsx';
import { AssignmentEditor } from './assignment.jsx';
import { IssueList } from './common.jsx';
import { GenerateDialog } from './generate.jsx';

export function App() {
  const [, setTick] = useState(0);
  useEffect(() => {
    const off = subscribe(() => setTick((x) => x + 1));
    setTick((x) => x + 1); // 구독 전에 바뀐 것 반영
    return off;
  }, []);
  const [showGen, setShowGen] = useState(false);
  const [panel, setPanel] = useState('issues'); // issues | yaml | null
  const f = activeFile();

  useEffect(() => {
    const onKey = (e) => {
      if (!(e.ctrlKey || e.metaKey)) return;
      if (e.target.matches('input, textarea, select') && e.key !== 's') return;
      if (e.key === 'z' && !e.shiftKey) (e.preventDefault(), undo());
      else if ((e.key === 'z' && e.shiftKey) || e.key === 'y') (e.preventDefault(), redo());
      else if (e.key === 's') (e.preventDefault(), activeFile() && save(activeFile()));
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
  return (
    <div class="app">
      <header class="top">
        <h1>서비스 에디터</h1>
        <span class={`mode mode-${b.type}`} title={modeHelp(b)}>
          {modeLabel(b)}
        </span>
        <span class="grow" />
        {b.type !== 'server' && canUseFolder() && <button onClick={doOpenFolder}>저장소 폴더 열기</button>}
        <button onClick={doImport}>파일 가져오기</button>
        <NewMenu />
        {b.canGenerate && (
          <button class="accent" onClick={() => setShowGen(true)} title="PBV 노선형 서비스만 서술로 만들 수 있습니다">
            서술로 만들기
          </button>
        )}
        <button disabled={!f || !isDirty(f)} onClick={() => save(f)}>
          {b.type === 'bundled' ? '내려받기' : '저장'}
        </button>
        {dirty.length > 1 && b.type !== 'bundled' && <button onClick={() => dirty.forEach(save)}>모두 저장 ({dirty.length})</button>}
      </header>
      <div class="body">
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
                <button class="small" onClick={undo} disabled={!f.history.length} title="Ctrl+Z">
                  되돌리기
                </button>
                <button class="small" onClick={redo} disabled={!f.future.length} title="Ctrl+Shift+Z">
                  다시
                </button>
                <button class="small" onClick={() => download(f.path, f.text)}>
                  내려받기
                </button>
                <button class="small" onClick={() => (!isDirty(f) || confirm('저장하지 않은 내용이 있습니다. 닫을까요?')) && closeFile(f.path)}>
                  닫기
                </button>
              </div>
              <div class="editor-area">{f.doc && !f.errors.length ? <Editor f={f} /> : <div class="pad err">YAML을 읽지 못했습니다. 아래 YAML 탭에서 고치세요.</div>}</div>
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
      </div>
      {state.notice && <Notice n={state.notice} />}
      {showGen && <GenerateDialog onClose={() => setShowGen(false)} />}
    </div>
  );
}

function Editor({ f }) {
  switch (viewOf(f.doc)) {
    case 'route':
      return <RouteEditor file={f} key={f.path} />;
    case 'spec':
      return <SpecEditor file={f} key={f.path} />;
    case 'fleet':
      return <FleetEditor file={f} key={f.path} />;
    case 'service':
      return f.doc.serviceType === 'drt' || f.doc.serviceType === 'robot-delivery' ? <ServiceEditor file={f} key={f.path} /> : <Raw f={f} />;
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
      'PBV 운행 계획',
      () => {
        const ctx = context();
        const tpl = latestTemplate(ctx, 'pbv-fixed-route');
        addDoc(newPbvPlan(taken(), tpl?.metadata.version, [...ctx.routes.keys()][0]), '# PBV 운행 계획 (서비스 에디터에서 만듦)');
      },
    ],
    ['DRT 서비스 설정', () => addDoc(newService(taken(), 'drt'), '# DRT 서비스 설정 (서비스 에디터에서 만듦)')],
    ['배송로봇 서비스 설정', () => addDoc(newService(taken(), 'robot-delivery'), '# 배송로봇 서비스 설정 (서비스 에디터에서 만듦)')],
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
      <h2>PBV·DRT·배송로봇 서비스 에디터</h2>
      <ol>
        <li>
          <b>PBV 노선형</b>: 지도에서 정류장을 찍어 노선을 만들고, 운행 계획(회차, 차량 수, 배차 간격)을 정합니다.
        </li>
        <li>
          <b>요청형 서비스</b>: DRT와 배송로봇 배송은 운영 구역·시간과 승하차·배송 조건만 정합니다. 요청이 오면 플랫폼이 배차합니다.
        </li>
        <li>
          <b>차량·로봇 등록</b>: 차고지·로봇 거점과 차량·로봇의 능력·정원·적재 조건을 등록합니다.
        </li>
        <li>
          <b>할당</b>: 등록한 차량을 서비스에 요일·시간별로 배정합니다. 같은 차량이 같은 시간에 두 곳에 잡히면 알려 줍니다.
        </li>
      </ol>
      <p class="muted">{modeHelp(b)}</p>
      <p>왼쪽 목록에서 파일을 고르거나 ‘새로 만들기’를 누르세요.</p>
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
      return doc.serviceType === 'drt' ? 'DRT' : '로봇';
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
  return '브라우저 단독 (예시 파일)';
}
function modeHelp(b) {
  if (b.type === 'server') return `저장소 폴더 ${b.repo || ''}에 바로 저장합니다.${b.canGenerate ? ' ‘서술로 만들기’로 PBV 노선과 운행 계획 초안을 만들 수 있습니다.' : ' 서술로 만들기를 쓰려면 Claude API 인증이 필요합니다.'}`;
  if (b.type === 'folder') return '고른 저장소 폴더에 바로 저장합니다. 서술로 만들기는 로컬 서버로 실행할 때만 쓸 수 있습니다.';
  return '저장소의 예시 파일을 불러왔습니다. 저장은 내려받기로 합니다. Chrome·Edge에서는 ‘저장소 폴더 열기’로 내 컴퓨터의 저장소에 바로 저장할 수 있고, 서술로 만들기는 로컬 서버로 실행할 때만 쓸 수 있습니다.';
}

async function save(f) {
  const b = state.backend || { type: 'bundled' };
  try {
    if (b.type === 'server') await server.save(f.path, f.text);
    else if (b.type === 'folder') await saveToFolder(b.dir, f.path, f.text);
    else {
      download(f.path, f.text);
      markSaved(f.path);
      notify(`${f.path.split('/').pop()}을 내려받았습니다. 저장소의 ${f.path}에 넣으세요.`, 'ok');
      return;
    }
    markSaved(f.path);
    notify(`${f.path} 저장함`, 'ok');
  } catch (e) {
    notify(`저장 실패: ${e.message}`, 'error');
  }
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
