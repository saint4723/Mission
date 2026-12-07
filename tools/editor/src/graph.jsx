// 태스크 흐름 그래프. 선후(after)는 실선 화살표, 만남(sync)은 점선, 같은 에이전트는 가는 점선.
// 태스크 가장자리의 손잡이를 끌어 다른 태스크에 놓으면 연결된다. 선을 누르면 끊는다.
import { useState, useRef, useMemo, useEffect } from 'preact/hooks';
import * as ops from './ops.js';
import { AGENT_LABEL } from './agent.js';
import { layout, edgesOf, curve, dragOrigin, NW, NH } from './layout.js';

const MODE_LABEL = { after: '선후 (after)', sync: '만남 (sync)', same: '같은 에이전트' };

export function Graph({ fx }) {
  const tasks = (fx.data?.tasks || []).filter((t) => t && typeof t.id === 'string');
  const sig = JSON.stringify(tasks.map((t) => [t.id, t.title, t.after, t.sync, t.assign?.sameAgentAs, t.requires, !!t.repeat]));
  const { nodes, width, height } = useMemo(() => layout(tasks), [sig]);
  const pos = new Map(nodes.map((n) => [n.id, n]));
  const edges = edgesOf(nodes);
  const [drag, setDrag] = useState(null); // { from, mode, x, y, over }
  const [showSame, setShowSame] = useState(false);
  const [zoom, setZoom] = useState(1);
  const svg = useRef(null);
  const dragRef = useRef(null);
  dragRef.current = drag;

  const at = (e) => {
    const r = svg.current.getBoundingClientRect();
    const s = width / r.width;
    return { x: (e.clientX - r.left) * s, y: (e.clientY - r.top) * s };
  };
  const nodeAt = (p) => nodes.find((n) => p.x >= n.x - 8 && p.x <= n.x + NW + 8 && p.y >= n.y - 8 && p.y <= n.y + NH + 8);

  const connect = (mode, from, to) => {
    if (!from || !to || from === to) return;
    fx.edit((doc) => {
      const err = mode === 'after' ? ops.addAfter(doc, from, to) : mode === 'sync' ? ops.addSync(doc, from, to, fx.data.inputs) : ops.setSameAgent(doc, from, to);
      if (err) fx.notify(err, 'warn');
      else
        fx.notify(
          mode === 'after'
            ? `${from} 다음에 ${to}가 오도록 연결했습니다.`
            : mode === 'sync'
              ? `${from}와 ${to}가 같은 장소·시간에 만나도록 양쪽에 sync를 넣었습니다. 만나는 곳(at)을 확인하세요.`
              : `${to}를 ${from}과 같은 에이전트가 수행하도록 했습니다.`,
        );
    });
  };

  useEffect(() => {
    if (!drag) return undefined;
    const move = (e) => {
      const p = at(e);
      setDrag((d) => d && { ...d, ...p, over: nodeAt(p)?.id || null });
    };
    const up = (e) => {
      const d = dragRef.current;
      const target = nodeAt(at(e));
      setDrag(null);
      if (d && target) connect(d.mode, d.from, target.id);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up);
    return () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
    };
  }, [drag ? `${drag.from}:${drag.mode}` : null, sig]);

  const disconnect = (e) => {
    const what = e.kind === 'after' ? `${e.from} → ${e.to} 선후 연결` : e.kind === 'sync' ? `${e.from} ⇄ ${e.to} 만남 연결` : `${e.to}의 같은 에이전트(${e.from}) 지정`;
    if (!window.confirm(`${what}을 끊을까요?`)) return;
    fx.edit((doc) => {
      if (e.kind === 'after') ops.removeAfter(doc, e.from, e.to);
      else if (e.kind === 'sync') ops.removeSync(doc, e.from, e.to);
      else ops.removeSameAgent(doc, e.to);
    });
    fx.notify(`${what}을 끊었습니다.`);
  };
  const hasErr = (id) => {
    const i = (fx.data?.tasks || []).findIndex((t) => t?.id === id);
    return [...fx.errors.keys()].some((k) => k === `tasks.${i}` || k.startsWith(`tasks.${i}.`));
  };
  const startDrag = (e, n, mode) => {
    e.stopPropagation();
    e.preventDefault();
    const o = dragOrigin(n, mode);
    setDrag({ from: n.id, mode, x: o.x, y: o.y, over: null });
  };
  const addTask = () =>
    fx.edit((doc) => {
      const id = ops.addTask(doc, { after: fx.selectedTask || undefined });
      fx.selectTask(id, true);
    });

  if (!tasks.length)
    return (
      <div class="pad">
        <p class="muted">태스크가 없습니다.</p>
        <button class="btn" onClick={addTask}>
          + 태스크
        </button>
      </div>
    );
  const rep = fx.data?.replicas;
  return (
    <div class="graphwrap">
      <div class="gtools">
        <span class="lg">
          <i class="sw after" />
          선후 (after)
        </span>
        <span class="lg">
          <i class="sw sync" />
          만남 (sync)
        </span>
        <label class="lg">
          <input type="checkbox" checked={showSame} onChange={(e) => setShowSame(e.currentTarget.checked)} />
          <i class="sw same" />
          같은 에이전트
        </label>
        <span class="lg">
          <i class="nd pbv" />
          PBV
        </span>
        <span class="lg">
          <i class="nd robot" />
          배송로봇
        </span>
        <span class="grow" />
        <span class="zoom">
          <button class="ib" title="축소" onClick={() => setZoom(Math.max(0.4, zoom - 0.15))}>
            −
          </button>
          <button class="ib" title="원래 크기" onClick={() => setZoom(1)}>
            {Math.round(zoom * 100)}%
          </button>
          <button class="ib" title="확대" onClick={() => setZoom(Math.min(1.6, zoom + 0.15))}>
            +
          </button>
        </span>
        <button class="btn sm" onClick={addTask}>
          + 태스크{fx.selectedTask ? ` (${fx.selectedTask} 다음)` : ''}
        </button>
      </div>
      <div class="ghelp muted">
        태스크 가장자리의 동그라미를 끌어 다른 태스크에 놓으세요. <b class="c-after">오른쪽</b>은 이 태스크 다음(after), <b class="c-sync">아래</b>는 만남(sync), <b class="c-same">위</b>는 같은 에이전트입니다. 선을 누르면 끊고, 태스크를 누르면 편집 칸에서 열립니다.
        {rep && (
          <>
            {' '}
            이 흐름 전체를 <b class="mono">{String(rep.count)}</b>개({rep.as}) 복제해 병렬로 실행합니다.
          </>
        )}
      </div>
      <div class="gscroll">
        <svg ref={svg} class={`graph ${drag ? 'dragging' : ''}`} viewBox={`0 0 ${width} ${height}`} width={width * zoom} height={height * zoom}>
          <defs>
            <marker id="ar" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M0,0 L10,5 L0,10 z" class="arrow" />
            </marker>
          </defs>
          {edges
            .filter((e) => showSame || e.kind !== 'same')
            .map((e) => {
              const a = pos.get(e.from);
              const b = pos.get(e.to);
              const label = e.kind === 'sync' ? (e.oneSided ? '⇄ 한쪽만' : '⇄ 만남') : '';
              const d = curve(a, b, e.kind);
              return (
                <g class={`edge ${e.kind} ${e.oneSided ? 'warn' : ''}`} onClick={() => disconnect(e)} data-edge={`${e.kind}:${e.from}:${e.to}`}>
                  <title>
                    {e.kind === 'after'
                      ? `${e.from} 다음에 ${e.to}`
                      : e.kind === 'sync'
                        ? `${e.from} ⇄ ${e.to} (만나는 곳: ${e.at ?? '미지정'})${e.oneSided ? '\n상대 태스크에는 sync가 없습니다' : ''}`
                        : `${e.to}는 ${e.from}과 같은 에이전트`}
                    {'\n'}누르면 연결을 끊습니다
                  </title>
                  <path d={d} class="hit" />
                  <path d={d} class={`e ${e.kind}`} marker-end={e.kind === 'after' ? 'url(#ar)' : undefined} />
                  {label && (
                    <text class="elbl" x={(a.x + b.x) / 2 + NW / 2 + 8} y={(a.y + b.y) / 2 + NH / 2 + 4}>
                      {label}
                    </text>
                  )}
                </g>
              );
            })}
          {drag && (() => {
            const o = dragOrigin(pos.get(drag.from), drag.mode);
            return <line class={`e drag ${drag.mode}`} x1={o.x} y1={o.y} x2={drag.x} y2={drag.y} />;
          })()}
          {nodes.map((n) => (
            <g
              class={`node ${n.kind} ${fx.selectedTask === n.id ? 'sel' : ''} ${hasErr(n.id) ? 'bad' : ''} ${drag?.over === n.id && drag.from !== n.id ? 'drop' : ''}`}
              transform={`translate(${n.x},${n.y})`}
              data-task={n.id}
              onClick={() => fx.selectTask(n.id, true)}
            >
              <title>{`${n.id} — ${n.title || ''}\n에이전트: ${AGENT_LABEL[n.kind]}\n능력: ${(n.requires || []).join(', ')}${n.repeat ? `\n반복: ${n.repeat.count}` : ''}`}</title>
              <rect width={NW} height={NH} rx="8" />
              <text class="nid" x="10" y="21">
                {n.id}
              </text>
              <text class="nttl" x="10" y="39">
                {(n.title || '').slice(0, 18)}
              </text>
              {n.repeat && (
                <text class="nbadge" x={NW - 10} y="21" text-anchor="end">
                  ↻
                </text>
              )}
              <circle class="handle after" data-handle="after" cx={NW} cy={NH / 2} r="7" onPointerDown={(e) => startDrag(e, n, 'after')} onClick={(e) => e.stopPropagation()}>
                <title>끌어서 "이 태스크 다음" 연결 (after)</title>
              </circle>
              <circle class="handle sync" data-handle="sync" cx={NW / 2} cy={NH} r="7" onPointerDown={(e) => startDrag(e, n, 'sync')} onClick={(e) => e.stopPropagation()}>
                <title>끌어서 "같은 장소·시간에 만남" 연결 (sync)</title>
              </circle>
              <circle class="handle same" data-handle="same" cx={NW / 2} cy="0" r="7" onPointerDown={(e) => startDrag(e, n, 'same')} onClick={(e) => e.stopPropagation()}>
                <title>끌어서 "같은 에이전트가 수행" 연결 (assign.sameAgentAs)</title>
              </circle>
            </g>
          ))}
        </svg>
      </div>
      {drag && (
        <div class="dragtip">
          {MODE_LABEL[drag.mode]}: {drag.from} → {drag.over && drag.over !== drag.from ? drag.over : '…'}
        </div>
      )}
    </div>
  );
}
