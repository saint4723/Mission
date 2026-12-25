// 첫 화면: 운영 서비스 카드 목록과 저장된 노선. 카드를 누르면 단계별 설정으로 들어간다.
import { state, context } from './store.js';
import { TYPE_INFO, serviceStatus, hoursText } from './wizard.jsx';

export function ServicesHome({ onOpen, onNew, onOpenRoute }) {
  const ctx = context();
  const services = state.files.filter((f) => f.doc?.kind === 'ServiceConfig' && TYPE_INFO[f.doc.serviceType]);
  const order = Object.keys(TYPE_INFO);
  services.sort((a, b) => order.indexOf(a.doc.serviceType) - order.indexOf(b.doc.serviceType) || String(a.doc.metadata?.title).localeCompare(String(b.doc.metadata?.title)));
  const routes = ctx ? [...ctx.registry.routes.values()] : [];
  const usedBy = (rid) => services.filter((s) => s.doc.serviceType === 'pbv-route' && s.doc.pbvRoute?.route === rid).length;
  return (
    <div class="home">
      <div class="home-head">
        <div>
          <h1>운영 서비스</h1>
          <p class="muted">서비스를 골라 단계별로 설정합니다. 차량 배정까지 마치면 플랫폼이 실시간으로 배차합니다.</p>
        </div>
        <button class="accent big" onClick={onNew}>
          + 새 서비스 만들기
        </button>
      </div>
      <div class="svc-grid">
        {services.map((f) => {
          const doc = f.doc;
          const info = TYPE_INFO[doc.serviceType];
          const st = serviceStatus(f);
          const sub =
            doc.serviceType === 'pbv-route'
              ? `${hoursText(doc.hours)} · ${doc.pbvRoute?.headwayMin}분 간격`
              : doc.serviceType === 'drt'
                ? `${hoursText(doc.hours)} · 최대 대기 ${doc.drt?.maxWaitMin}분 · 합승 없음`
                : doc.serviceType === 'pbv-delivery'
                  ? `${hoursText(doc.hours)} · 한 건 최대 ${doc.pbvDelivery?.maxWeightKg}kg`
                : doc.serviceType === 'relay-delivery'
                  ? `${hoursText(doc.hours)} · 중계거점 ${(doc.relayDelivery?.relayHubs || []).length}곳 · 환적 방식 ${(doc.relayDelivery?.transferMethods || []).length}가지`
                  : `${hoursText(doc.hours)} · 거점 ${(doc.robotDelivery?.hubs || []).length}곳`;
          return (
            <div class="svc-card">
              <div class="svc-top">
                <span class={`tbadge ${info.cls}`}>{info.label}</span>
                <span class={`status ${st.badge.cls}`}>{st.badge.text}</span>
              </div>
              <h2>{doc.metadata?.title || doc.metadata?.id}</h2>
              <p class="muted small">{sub}</p>
              <p class="muted small">
                {info.agentWord} {st.agents.length ? st.agents.join(', ') : '없음'}
              </p>
              <div class="checks">
                {st.checks.map((c) => (
                  <span class={`check-chip${c.ok ? ' ok' : ''}`}>
                    <span aria-hidden="true">{c.ok ? '✓' : '○'}</span> {c.label}
                  </span>
                ))}
              </div>
              <button onClick={() => onOpen(f.path, st.checks.findIndex((c) => !c.ok))}>{st.checks.every((c) => c.ok) && !f.issues.length ? '설정 보기' : '이어서 설정'}</button>
            </div>
          );
        })}
        {!services.length && <p class="muted">아직 서비스가 없습니다. ‘새 서비스 만들기’를 누르세요.</p>}
      </div>
      <section class="home-routes">
        <h3>저장된 노선</h3>
        <p class="muted small">노선은 따로 저장해 두고 여러 PBV 노선 서비스에서 다시 씁니다.</p>
        <div class="route-chips">
          {routes.map((r) => (
            <button onClick={() => onOpenRoute(r.metadata.id)}>
              {r.metadata.title || r.metadata.id} · 정류장 {(r.stops || []).length}개 · 서비스 {usedBy(r.metadata.id)}개
            </button>
          ))}
        </div>
      </section>
    </div>
  );
}

export function NewServiceDialog({ onPick, onClose }) {
  return (
    <div class="modal-bg" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div class="modal" role="dialog" aria-label="새 서비스 만들기">
        <h3>어떤 서비스를 만들까요?</h3>
        <div class="type-pick">
          {Object.entries(TYPE_INFO).map(([t, info]) => (
            <button class={`type-card ${info.cls}`} onClick={() => onPick(t)}>
              <span class={`tbadge ${info.cls}`}>{info.label}</span>
              <b>{info.long}</b>
              <span class="muted small">{info.desc}</span>
              <span class="muted small">{info.steps.slice(0, 4).join(' → ')}</span>
            </button>
          ))}
        </div>
        <div class="btn-row end">
          <button onClick={onClose}>취소</button>
        </div>
      </div>
    </div>
  );
}
