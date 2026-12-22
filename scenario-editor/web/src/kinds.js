// 에디터가 다루는 문서 종류, 저장 폴더, 새 문서 틀
export const FOLDERS = ['routes', 'examples', 'templates', 'odd', 'fleet', 'services', 'assignments', 'transfer-points', 'relay-hubs', 'lockers'];

// 문서 → 에디터 화면 종류
export function viewOf(doc) {
  if (!doc || typeof doc !== 'object') return 'raw';
  switch (doc.kind) {
    case 'Route':
      return 'route';
    case 'MissionSpec':
      return 'spec';
    case 'Fleet':
      return 'fleet';
    case 'ServiceConfig':
      return 'service';
    case 'Assignment':
      return 'assignment';
    case 'OddZoneSet':
      return 'odd';
    default:
      return 'raw';
  }
}

// 왼쪽 목록의 묶음
export const GROUPS = [
  { id: 'service', label: '서비스', hint: 'PBV 노선 서비스, 호출형 DRT, 배송로봇 배송', match: (d) => d?.kind === 'ServiceConfig' },
  { id: 'pbv', label: '노선·운행 계획', hint: '지도에서 그린 노선과 1회성 PBV 운행 계획', match: (d) => d?.kind === 'Route' || (d?.kind === 'MissionSpec' && d.template?.name === 'pbv-fixed-route') },
  { id: 'odd', label: 'ODD 구역', hint: '구역별 도로 종류, 제한 속도, 시간대, 날씨, 보도 폭·경사', match: (d) => d?.kind === 'OddZoneSet' },
  { id: 'fleet', label: '차량·로봇 등록', hint: '차량과 로봇, 차고지·거점', match: (d) => d?.kind === 'Fleet' },
  { id: 'assignment', label: '할당', hint: '등록한 차량을 서비스에 요일·시간별로 배정', match: (d) => d?.kind === 'Assignment' },
  { id: 'other', label: '기타 (읽기 전용)', hint: '템플릿, 다른 주문', match: () => true },
];

export function groupOf(doc) {
  return GROUPS.find((g) => g.match(doc)).id;
}

export function titleOf(doc, path) {
  const m = doc?.metadata || {};
  return m.title || m.name || m.id || path.split('/').pop();
}

// 문서 종류와 id로 저장 위치를 정한다
export function suggestPath(doc) {
  const m = doc?.metadata || {};
  const safe = (s) => String(s || 'new').replace(/[^A-Za-z0-9._-]/g, '_');
  switch (doc?.kind) {
    case 'Route':
      return `routes/${safe(m.id)}.yaml`;
    case 'Fleet':
      return `fleet/${safe(m.id)}.yaml`;
    case 'ServiceConfig':
      return `services/${safe(m.id)}.yaml`;
    case 'Assignment':
      return `assignments/${safe(m.id)}.yaml`;
    case 'OddZoneSet':
      return `odd/${safe(m.id)}.yaml`;
    case 'MissionSpec':
      return `examples/${safe(doc.template?.name || 'order')}.${safe(m.id)}.yaml`;
    case 'MissionTemplate':
      return `templates/${safe(m.name)}.yaml`;
    default:
      return `examples/${safe(m.id)}.yaml`;
  }
}
