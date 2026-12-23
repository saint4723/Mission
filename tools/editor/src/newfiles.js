// 새 파일 뼈대
import { templateKey } from './validate.js';

export function newDocText(kind, ctx) {
  const api = 'apiVersion: mission.platform/v1alpha1';
  if (kind === 'MissionTemplate')
    return `# 임무 템플릿: (이름)
${api}
kind: MissionTemplate
metadata:
  name: new-template
  version: "0.1.0"
  title: 새 임무 템플릿
  serviceType: parcel-delivery

inputs:
  destination:
    type: location
    description: 도착지

tasks:
  - id: go
    title: 도착지로 이동
    requires: [navigate.sidewalk]
    actions:
      - action: navigate
        params: { to: "\${inputs.destination}" }

exceptions:
  agentFailure:
    - do: holdSafe
      target: affected
    - do: escalate
      target: operator
`;
  if (kind === 'MissionSpec') {
    const first = [...ctx.templates.values()][0];
    const name = first?.metadata?.name || 'robot-parcel-delivery';
    const ver = String(first?.metadata?.version || '0.1.0');
    void templateKey;
    return `# 임무 명세(주문)
${api}
kind: MissionSpec
metadata:
  id: ORD-NEW
  requestedBy:
    role: operator
template:
  name: ${name}
  version: "${ver}"
params: {}
priority: 5
`;
  }
  if (kind === 'Route')
    return `# 노선
${api}
kind: Route
metadata:
  id: new-route
  version: "0.1.0"
  title: 새 노선
odd: road-zone
shape: round-trip
defaultDwellSec: 30
stops:
  - id: S01
    name: 기점
    location: { mapId: demo-map, x: 0, y: 0 }
  - id: S02
    name: 종점
    location: { mapId: demo-map, x: 1000, y: 0 }
`;
  if (kind === 'LockerSet')
    return `# 무인보관함 목록
${api}
kind: LockerSet
metadata:
  id: new-area
  version: "0.1.0"
  title: 새 무인보관함 목록
lockers:
  - id: LK01
    name: 무인보관함 1
    location: { mapId: demo-map, x: 0, y: 0 }
    stopPoint: { mapId: demo-map, x: 0, y: -3, theta: 1.57 }
    handoverModes: [solutionLed]
    compartments:
      - { size: S, count: 10 }
`;
  return `# 중계거점 목록
${api}
kind: RelayHubSet
metadata:
  id: new-area
  version: "0.1.0"
  title: 새 중계거점 목록
hubs:
  - id: HUB01
    name: 중계거점 1
    location: { mapId: demo-map, x: 0, y: 0 }
    roadZone: road-zone
    sidewalkZone: sidewalk-zone
    methods: [staffManual]
    staffHours: ["08:00-20:00"]
    storage: false
    capacity: 1
`;
}
