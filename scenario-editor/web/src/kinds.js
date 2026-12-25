// 에디터가 다루는 문서 종류, 저장 폴더, 새 문서 틀
// 설정 파일(노선·ODD·차량·서비스·할당·중계거점·보관함)은 저장소 최상위와 YAML/ 아래 두 곳에서 모두 읽는다.
// templates, examples는 최상위에만 있다. 에디터 안의 경로는 실제 저장소 경로(YAML/services/x.yaml 등)다.
export const DATA_DIR = 'YAML';
export const CONFIG_FOLDERS = ['routes', 'odd', 'fleet', 'services', 'assignments', 'relay-hubs', 'lockers', 'infra'];
const TOP_FOLDERS = ['routes', 'examples', 'templates', 'odd', 'fleet', 'services', 'assignments', 'relay-hubs', 'lockers', 'infra'];
export const FOLDERS = [...TOP_FOLDERS, ...CONFIG_FOLDERS.map((f) => `${DATA_DIR}/${f}`)];

// 에디터가 읽고 쓰는 YAML 경로인가 (폴더/파일.yaml, 설정 폴더는 YAML/폴더/파일.yaml도)
export function isEditorPath(p) {
  const m = /^(?:(YAML)\/)?([^/]+)\/[^/]+\.ya?ml$/.exec(p || '');
  return !!m && (m[1] ? CONFIG_FOLDERS.includes(m[2]) : TOP_FOLDERS.includes(m[2]));
}

// 새 설정 파일을 둘 곳: 열린 파일 중에 YAML/ 아래 것이 있으면 YAML/, 아니면 최상위
let dataPrefix = '';
export function setDataPrefixFrom(paths) {
  dataPrefix = paths.some((p) => p.startsWith(`${DATA_DIR}/`)) ? `${DATA_DIR}/` : '';
}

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
    case 'RelayHubSet':
    case 'LockerSet':
    case 'InfraSet':
      return 'relay';
    default:
      return 'raw';
  }
}

// 왼쪽 목록의 묶음
export const GROUPS = [
  { id: 'service', label: '서비스', hint: 'PBV 노선 서비스, 호출형 DRT, 배송로봇 배송, 연계 배송', match: (d) => d?.kind === 'ServiceConfig' },
  { id: 'pbv', label: '노선·운행 계획', hint: '지도에서 그린 노선과 1회성 PBV 운행 계획', match: (d) => d?.kind === 'Route' || (d?.kind === 'MissionSpec' && d.template?.name === 'pbv-fixed-route') },
  { id: 'odd', label: 'ODD 구역', hint: '구역별 도로 종류, 제한 속도, 시간대, 날씨, 보도 폭·경사', match: (d) => d?.kind === 'OddZoneSet' },
  { id: 'relay', label: '중계거점·보관함·인프라', hint: 'PBV와 배송로봇이 화물을 넘기는 곳, 무인보관함, 교통 정보를 모으는 이동형 인프라', match: (d) => ['RelayHubSet', 'LockerSet', 'InfraSet'].includes(d?.kind) },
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
      return `${dataPrefix}routes/${safe(m.id)}.yaml`;
    case 'Fleet':
      return `${dataPrefix}fleet/${safe(m.id)}.yaml`;
    case 'ServiceConfig':
      return `${dataPrefix}services/${safe(m.id)}.yaml`;
    case 'Assignment':
      return `${dataPrefix}assignments/${safe(m.id)}.yaml`;
    case 'OddZoneSet':
      return `${dataPrefix}odd/${safe(m.id)}.yaml`;
    case 'RelayHubSet':
      return `${dataPrefix}relay-hubs/${safe(m.id)}.yaml`;
    case 'LockerSet':
      return `${dataPrefix}lockers/${safe(m.id)}.yaml`;
    case 'InfraSet':
      return `${dataPrefix}infra/${safe(m.id)}.yaml`;
    case 'MissionSpec':
      return `examples/${safe(doc.template?.name || 'order')}.${safe(m.id)}.yaml`;
    case 'MissionTemplate':
      return `templates/${safe(m.name)}.yaml`;
    default:
      return `examples/${safe(m.id)}.yaml`;
  }
}
