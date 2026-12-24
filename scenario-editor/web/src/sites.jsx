// 차고지·로봇 거점 고르기: 어디에 있고 얼마나 멀고 어떤 차량이 소속인지 보면서 고른다.
// PBV 노선의 출발·복귀 차고지, 배송로봇의 배송 거점, 차량의 소속 거점이 같이 쓴다.
import { useState } from 'preact/hooks';
import { state, edit, context, frameFor } from './store.js';
import { Text, PickCard, issuesAt } from './form.jsx';
import { metersBetween, middleOf } from './geo.js';
import { newSite } from './newdocs.js';
import { parseYaml } from './yamlio.js';

export const SITE_LABEL = { depot: '차고지', robotBase: '로봇 거점' };
const TYPE_LABEL = { pbv: 'PBV', robot: '배송로봇' };

const nameOf = (s) => s.name || s.id;
const latLngOf = (loc) => frameFor(loc.mapId).latLngOf(loc);
export const siteFileOf = (id) => state.files.find((f) => f.doc?.kind === 'Fleet' && (f.doc.sites || []).some((s) => s.id === id));
export const distanceText = (m) => (m < 1000 ? `${Math.round(m / 10) * 10}m` : `${(m / 1000).toFixed(1)}km`);

// 거점을 가까운 순서로. from: 거리를 잴 위치([위도, 경도]), 없으면 등록한 순서
export function sitesByDistance(kind, from) {
  const out = [...context().registry.sites.values()].filter((s) => !kind || s.kind === kind).map((site) => ({ site, meters: from && site.location ? metersBetween(from, latLngOf(site.location)) : null }));
  return from ? out.sort((a, b) => (a.meters ?? Infinity) - (b.meters ?? Infinity)) : out;
}
export const firstStopAt = (route) => (route?.stops?.[0]?.location ? latLngOf(route.stops[0].location) : null);
export const areaMiddle = (area) => (area?.length >= 3 ? middleOf(area.map(latLngOf)) : null);

// 이 거점에 소속된 차량: "PBV 3대 (PBV-01, PBV-02, PBV-03)"
export function residentsText(siteId) {
  const mine = [...context().registry.agents.values()].filter((a) => a.home === siteId);
  if (!mine.length) return '소속 차량 없음';
  return Object.keys(TYPE_LABEL)
    .map((t) => [t, mine.filter((a) => a.type === t).map((a) => a.id)])
    .filter(([, ids]) => ids.length)
    .map(([t, ids]) => `소속 ${TYPE_LABEL[t]} ${ids.length}대 (${ids.length > 4 ? `${ids.slice(0, 4).join(', ')} 외` : ids.join(', ')})`)
    .join(' · ');
}

// 배정한 차량들의 실제 소속 거점: [{ site, home, ids }]. 소속이 없거나 등록에 없으면 site가 없다
export function homesOf(agentIds) {
  const { agents, sites } = context().registry;
  const out = new Map();
  for (const id of agentIds) {
    const home = agents.get(id)?.home;
    if (!out.has(home)) out.set(home, { home, site: sites.get(home), ids: [] });
    out.get(home).ids.push(id);
  }
  return [...out.values()];
}
export const homesText = (agentIds) => homesOf(agentIds).map((h) => `${h.ids.join(', ')}: ${h.site ? nameOf(h.site) : '소속 차고지 없음'}`).join(' · ');

// 지도에서 새로 추가해 아직 저장하지 않은 거점인지 (저장 전까지는 끌어서 옮기거나 뺄 수 있다)
export function isUnsavedSite(id) {
  const f = siteFileOf(id);
  return !!f && !(parseYaml(f.savedText).doc?.sites || []).some((s) => s.id === id);
}
export const moveSite = (id, location) => edit((d) => (d.sites.find((s) => s.id === id).location = location), siteFileOf(id).path);

// 새 차고지를 차량 등록 파일에 넣고 id를 돌려준다. 배정한 차량이 있는 파일을 먼저 쓴다
export function addDepot(location, agentIds) {
  const fleets = state.files.filter((f) => f.doc?.kind === 'Fleet');
  const file = fleets.find((f) => (f.doc.agents || []).some((a) => agentIds.includes(a.id))) || fleets[0];
  const site = newSite('depot', new Set(context().registry.sites.keys()), location);
  edit((d) => (d.sites ||= []).push(site), file.path);
  return site.id;
}

// onOpen을 주면 옆에 그 거점을 고치러 가는 버튼을 둔다
function SiteCard({ entry: { site, meters }, on, onClick, radio, nearest, from, showKind, onOpen }) {
  const card = (
    <PickCard on={on} radio={radio} onClick={onClick} title={nameOf(site)} tag={nearest ? '가장 가까움' : ''}>
      <span class="muted small">{[showKind && SITE_LABEL[site.kind], meters !== null && `${from}까지 직선 ${distanceText(meters)}`, residentsText(site.id)].filter(Boolean).join(' · ')}</span>
    </PickCard>
  );
  if (!onOpen) return card;
  return (
    <div class="site-row">
      {card}
      <button class="small" title={`‘${nameOf(site)}’의 위치와 이름을 ‘차량·로봇’ 화면에서 고칩니다`} onClick={() => onOpen(site.id)}>
        고치기
      </button>
    </div>
  );
}

// PBV 노선의 출발·복귀 차고지. 지도(RouteMap)와 placing을 함께 쓴다
export function DepotPick({ f, route, agentIds, placing, setPlacing, onOpenSite }) {
  const depot = f.doc.pbvRoute.depot;
  const set = (id) => edit((d) => (id ? (d.pbvRoute.depot = id) : delete d.pbvRoute.depot), f.path);
  const list = sitesByDistance('depot', firstStopAt(route));
  const homes = homesOf(agentIds);
  const others = depot ? homes.filter((h) => h.home !== depot) : [];
  const fresh = depot && isUnsavedSite(depot) ? context().registry.sites.get(depot) : null;
  const hasFleet = state.files.some((x) => x.doc?.kind === 'Fleet');
  const drop = () => {
    const file = siteFileOf(depot);
    set(null);
    edit((d) => (d.sites = d.sites.filter((s) => s.id !== depot)), file.path);
  };
  return (
    <div>
      <h3 class="sub">출발·복귀 차고지</h3>
      <p class="muted small">왼쪽 지도의 차고지나 아래 목록을 눌러 고릅니다.{list.length > 1 && route?.stops?.length ? ' 첫 정류장에서 가까운 순서입니다.' : ''}</p>
      <div class="vehicles">
        <PickCard on={!depot} radio onClick={() => set(null)} title="차량마다 자기 소속 차고지">
          {homes.map((h) => (
            <span class={h.site ? 'muted small' : 'v-warn'}>
              {h.ids.join(', ')} → {h.site ? nameOf(h.site) : '소속 차고지가 없습니다. ‘차량·로봇’ 메뉴에서 정하세요'}
            </span>
          ))}
          {!homes.length && <span class="muted small">아직 배정한 차량이 없습니다. 다음 단계에서 차량을 배정하면 실제 차고지가 여기에 보입니다.</span>}
        </PickCard>
        {list.map((entry, i) => (
          <SiteCard key={entry.site.id} entry={entry} radio on={entry.site.id === depot} onClick={() => set(entry.site.id)} nearest={i === 0 && list.length > 1 && entry.meters !== null} from="첫 정류장" onOpen={onOpenSite} />
        ))}
      </div>
      {issuesAt(f.issues, 'pbvRoute', 'depot').map((i) => (
        <div class="err">{i.msg}</div>
      ))}
      {others.length > 0 && <p class="muted small">배정한 차량 중 소속이 다른 차량: {others.map((h) => `${h.ids.join(', ')} (${h.site ? nameOf(h.site) : '소속 없음'})`).join(' · ')}</p>}
      {fresh && (
        <div class="site-new">
          <label class="field">
            <span class="lbl">새 차고지 이름</span>
            <Text value={fresh.name} onChange={(v) => (v.trim() ? edit((d) => (d.sites.find((s) => s.id === depot).name = v.trim()), siteFileOf(depot).path) : false)} />
          </label>
          <button onClick={drop}>추가 취소</button>
          <span class="hint">지도에서 끌어 위치를 고칠 수 있습니다. 마지막 단계에서 저장하면 차량 등록 파일({siteFileOf(depot).path.split('/').pop()})에도 함께 저장됩니다.</span>
        </div>
      )}
      <div class="btn-row">
        <button class={placing ? 'on' : ''} disabled={!hasFleet} onClick={() => setPlacing(!placing)}>
          {placing ? '추가 그만두기' : '+ 지도에서 새 차고지 추가'}
        </button>
        {placing && <span class="small">왼쪽 지도에서 차고지 자리를 누르세요</span>}
        {!hasFleet && <span class="muted small">차량 등록 파일이 없습니다. ‘차량·로봇’ 메뉴에서 먼저 만드세요.</span>}
      </div>
    </div>
  );
}

// 배송로봇 서비스의 배송 거점 (여러 곳)
export function BasePick({ value, area, onChange, onOpenSite }) {
  const list = sitesByDistance('robotBase', areaMiddle(area));
  return (
    <div class="vehicles">
      {list.map((entry, i) => {
        const { id } = entry.site;
        const on = value.includes(id);
        return <SiteCard key={id} entry={entry} on={on} onClick={() => onChange(on ? value.filter((x) => x !== id) : [...value, id])} nearest={i === 0 && list.length > 1 && entry.meters !== null} from="배송 구역 가운데" onOpen={onOpenSite} />;
      })}
    </div>
  );
}

// 차량의 소속 거점. 차종에 맞는 거점(PBV는 차고지, 로봇은 로봇 거점)만 먼저 보인다
export function HomePick({ agent, onChange, picking, setPicking }) {
  const kind = agent.type === 'pbv' ? 'depot' : 'robotBase';
  const [all, setAll] = useState(false);
  const list = sitesByDistance();
  const shown = list.filter(({ site }) => all || site.kind === kind || site.id === agent.home);
  return (
    <div class="field wide">
      <span class="lbl">소속 거점</span>
      <div class="vehicles site-grid">
        {shown.map((entry) => (
          <SiteCard key={entry.site.id} entry={entry} radio on={entry.site.id === agent.home} onClick={() => onChange(entry.site.id)} showKind />
        ))}
        <PickCard on={!agent.home} radio onClick={() => onChange(undefined)} title="없음" />
      </div>
      <div class="btn-row">
        <button class={`small${picking ? ' on' : ''}`} onClick={() => setPicking(!picking)}>
          {picking ? '지도에서 고르기 그만두기' : '지도에서 고르기'}
        </button>
        {(all || shown.length < list.length) && (
          <button class="link small" onClick={() => setAll(!all)}>
            {all ? `${SITE_LABEL[kind]}만 보기` : '다른 종류의 거점도 보기'}
          </button>
        )}
      </div>
    </div>
  );
}
