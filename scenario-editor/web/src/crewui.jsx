// 배차 간격에 필요한 차량 수와 모자람을 보여 주는 부품. 길망은 처음 쓸 때 한 번만 받는다.
import { state, context, refresh } from './store.js';
import { crewPlan, roadNetwork, CRUISE } from './crew.js';
import { todayIso } from './newdocs.js';

// 길망은 YAML/road-network/나 road-network/에 있다. 둘 다 있으면 플랫폼 서버처럼 YAML/ 쪽을 쓴다
const urls = (found) => Object.keys(found).sort().map((k) => found[k]);
const roadsUrl = [
  ...urls(import.meta.glob('../../../YAML/road-network/*.json', { query: '?url', import: 'default', eager: true })),
  ...urls(import.meta.glob('../../../road-network/*.json', { query: '?url', import: 'default', eager: true })),
][0];

const roads = { status: 'idle', net: null }; // idle | loading | ready | failed(직선으로 어림)

async function loadRoads() {
  roads.status = 'loading';
  try {
    if (!roadsUrl) throw new Error('길망 파일이 없음');
    const r = await fetch(roadsUrl);
    if (!r.ok) throw new Error(`길망 ${r.status}`);
    roads.net = roadNetwork(await r.json());
    roads.status = 'ready';
  } catch (err) {
    console.warn(err);
    roads.status = 'failed';
  }
  refresh();
}

// PBV 노선 서비스 문서의 차량 수 계산. 길망을 받는 중이거나 아직 계산할 수 없으면 null
export function crewOf(doc) {
  if (doc.serviceType !== 'pbv-route') return null;
  if (roads.status === 'idle') loadRoads();
  if (roads.status === 'loading') return null;
  return crewPlan(doc, context().registry, state.files.filter((f) => f.doc?.kind === 'Assignment').map((f) => f.doc), roads.net, todayIso());
}

export const shortBy = (crew) => Math.max(0, ...(crew?.gaps || []).map((g) => g.need - g.have));

const hm = (m) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(Math.floor(m % 60)).padStart(2, '0')}`;
const when = (g, dayText) => `${dayText(g.days)} ${hm(g.from)}${g.to > g.from ? `~${hm(g.to)}` : ''} 출발`;

// onAssign: 차량 할당 단계로 가기 (그 단계 안에서는 주지 않는다)
export function CrewNote({ doc, dayText, onAssign }) {
  const crew = crewOf(doc);
  if (!crew) return roads.status === 'loading' ? <p class="muted small">필요한 차량 수를 계산하는 중입니다.</p> : <p class="muted small">노선과 운행 시간, 배차 간격을 정하면 필요한 차량 수를 알려 드립니다.</p>;
  const go = onAssign && (
    <button class="small" onClick={onAssign}>
      차량 할당으로
    </button>
  );
  return (
    <div class="crew" aria-live="polite">
      <p class="crew-need">
        {doc.pbvRoute.headwayMin}분 간격으로 운행하려면 차량 <b>{crew.need}대</b>가 필요합니다.
      </p>
      <p class="muted small">
        한 회차에 정차를 포함해 약 {Math.round(crew.minutes)}분이 걸립니다. 신호와 정체를 감안해 {roads.net ? '도로를' : '(길 정보를 받지 못해) 직선 거리를'} 제한 속도의 {CRUISE * 100}%로 달린다고 보고 어림한 값입니다.
      </p>
      {crew.pool < crew.need && <p class="warn-box">등록된 PBV 가운데 이 서비스의 ODD와 정원에 맞는 차량이 {crew.pool}대뿐입니다. 차량을 더 등록하거나 배차 간격을 늘려야 합니다.</p>}
      {!crew.planned ? (
        <p class="warn-box">앞으로 운행할 기간에 배정한 차량이 없습니다. {go}</p>
      ) : crew.gaps.length ? (
        <div class="warn-box" role="alert">
          <b>배정한 차량이 {shortBy(crew)}대 모자랍니다</b>
          {crew.gaps.map((g) => (
            <div class="small">
              {when(g, dayText)}: {g.need}대 필요, 조건에 맞는 배정 {g.have}대
              {g.minHeadway ? ` (이 대수로 운행하려면 간격을 ${g.minHeadway}분 이상으로)` : ' (이 회차들은 운행하지 못함)'}
            </div>
          ))}
          {go}
        </div>
      ) : (
        <p class="ok-text small">✓ 배정한 차량으로 모든 시간대의 배차 간격을 지킬 수 있습니다.</p>
      )}
    </div>
  );
}
