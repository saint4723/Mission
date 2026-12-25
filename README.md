# Mission: 선언적 임무 정의 파일

이기종 다중 모빌리티 통합 운영 플랫폼의 **임무 정의 파일** 문법과 예시입니다.
보고서 3.3절(임무 명세 모델)의 4계층 구조와 YAML 예시를 출발점으로 합니다.

| 계층 | 파일 | 작성 주체 | 위치 |
|---|---|---|---|
| 임무 템플릿 (MissionTemplate) | 서비스 유형별 표준 흐름, 요구 능력, 예외 규칙 | 서비스 설계자 | `templates/` |
| 임무 명세 (MissionSpec) | 템플릿 + 요청별 파라미터 (개별 주문) | 시민, 사업자, 운영자, 스케줄러 | `examples/` |
| 태스크 | 템플릿의 `tasks` 항목. 실행 엔진이 분해·할당 | 실행 엔진 | 템플릿 안 |
| 액션 | 태스크의 `actions`. VDA 5050 order로 변환 | 상호운용성 계층 | 템플릿 안 |
| 노선 (Route) | 정류장 순서, 정차 시간, 경유 지점 | 운영자, 지도 담당 | `routes/` |
| 중계거점 목록 (RelayHubSet) | 위치, 가능한 환적 방식, 현장요원 근무 시간, 연결된 무인보관함, 거점 보관 가능 여부, 접근 ODD, 동시 환적 수, 운영 시간, 최대 화물 크기 | 운영자, 지도 담당 | `YAML/relay-hubs/` |
| 무인보관함 목록 (LockerSet) | 칸 크기, 인계 방식(솔루션 주도 / DR 주도), 정지 지점 | 운영자, 지도 담당 | `YAML/lockers/` |
| 이동형 인프라 목록 (InfraSet) | 교통 정보를 모으는 장치의 이름과 설치 위치 | 운영자, 지도 담당 | `YAML/infra/` |
| ODD 구역 (OddZoneSet) | 구역별 지도 다각형, 도로 종류, 제한 속도, 허용 시간대·날씨, 보도 폭·경사 | 운영자, 안전 담당 | `odd/` |
| 서비스 설정 (ServiceConfig) | PBV 노선 서비스(노선·시간표·배차 간격), 호출형 DRT(합승 없는 문 앞 운행), 배송로봇 배송, PBV 화물(정차 금지 구역·함께 싣기), 연계 배송(중계거점·환적 방식)의 운영 조건과 필요한 ODD | 서비스 운영자 | `services/` |
| 차량 등록 (Fleet), 할당 (Assignment) | 차량·로봇과 운행 가능한 ODD, 기간·요일·시간대별 서비스 배정 | 운영자 | `fleet/`, `assignments/` |

`routes/`, `odd/`, `fleet/`, `services/`, `assignments/`, `relay-hubs/`, `lockers/`는 서비스 에디터의 저장 폴더인 `YAML/` 아래에 있습니다(예: `YAML/routes/`). 검사 도구는 저장소 최상위의 같은 이름 폴더도 함께 읽습니다.

문법은 JSON Schema(`spec/schema/`)로 정의하고 `tools/validate.py`로 검증합니다.

## 서비스 유형과 템플릿
템플릿의 `metadata.serviceType`은 서비스 유형 3가지 중 하나입니다.

| serviceType | 서비스 유형 | 템플릿 |
|---|---|---|
| `passenger-transit` | 1. PBV 단독 노선형 | `pbv-fixed-route` |
| `parcel-delivery` | 2. 실외배송로봇 단독 | `robot-parcel-delivery` |
| `transfer-delivery` | 3. PBV와 실외배송로봇 연계 | `relay-staff-delivery`, `relay-locker-delivery`, `relay-robot-boarding-delivery`, `lastmile-transfer-delivery` |

1. PBV 정기 노선 운행: `templates/pbv-fixed-route.yaml` (초안 v0.3.0)
   - 운행 횟수(`tripCount`), 투입 차량 수(`vehicleCount`), 첫 출발 시각, 배차 간격, 차고지, 최소 정원, 최소 배터리를 주문에서 지정
   - 차량마다 회송 → 배정된 회차 반복 운행 → 차고지 복귀
   - 예시 주문: `examples/pbv-fixed-route.weekday-am.yaml`, 예시 노선: `YAML/routes/route-demo-01.yaml`
2. 실외배송로봇 단독 배송: `templates/robot-parcel-delivery.yaml` (초안 v0.2.0)
   - 픽업지 이동 → 적재 → 수령지(건물 출입구 앞) 이동 → PIN 또는 QR 인증 후 전달 → 거점 복귀
   - 수령인이 10분 안에 나오지 않으면 픽업지로 반송, 1건 = 1임무
   - 예시 주문: `examples/robot-parcel-delivery.order-1024.yaml`
   - PBV가 사람과 사람 사이를 바로 나르는 화물은 `templates/pbv-parcel-delivery.yaml`. 마친 뒤의 이동은 임무에 넣지 않음
3. PBV와 실외배송로봇 연계 배송: 환적 방식마다 템플릿 하나
   - `relay-staff-delivery` (v0.1.0, `staffManual`): 배송로봇1 → 출발지 거점 현장요원 → PBV 간선 → 도착지 거점 현장요원 → 배송로봇2.
     거점에서 현장요원이 받아 두므로 에이전트끼리 `sync` 없이 `after`로만 잇고, 상대가 늦으면 현장요원이 보관
   - `relay-locker-delivery` (v0.1.0, `lockerVia`): 배송로봇1이 출발지 거점의 무인보관함(`originLocker`)에 넣고 현장요원이 꺼내 PBV에 적재. 도착지는 현장요원 수작업
   - `relay-robot-boarding-delivery` (v0.1.0, `robotBoarding`): 배송로봇 한 대가 화물을 실은 채 PBV에 탑승(`board`)하고 도착지 거점에서 하차(`alight`). 탑승·하차는 PBV 태스크와 `sync`.
     간선은 이 임무에 배차된 PBV를 가정하고, 고정노선 운행편에 태우는 경우는 다음 단계에서 다룸
   - `lastmile-transfer-delivery` (v0.4.0, `direct`, 1차년도 관문 임무): PBV가 물류 허브(`pickup`)에서 싣고 중계거점에서 배송로봇에 직접 넘김(`transfer-out`과 `transfer-in`을 `sync`)
   - 공통 입력 이름: `pickup`, `destination`, `parcel`, `deadline`, `oddZone`, `minBatteryPct`(배송로봇), `pbvMinBatteryPct`, `handoverMethod`. 단독 배송과 이름을 맞춰 한 주문으로 모두 후보가 될 수 있음
   - 중계거점은 `originHub`·`destHub`(직접 환적은 `relayHub`)로 지정, 비우면 엔진이 가까운 사용 가능 거점을 고름. PBV 도로 구역(`roadZone`)은 비우면 거점의 값
   - 복귀는 임무 안 태스크로 두고 목적지는 `${agent.home}`(그 에이전트의 소속 거점·차고지)
   - 고장: 싣기 전이면 재할당, 실은 뒤면 운영자 현장 회수 (추천안)
   - 예시 주문: `examples/relay-*.order-200*.yaml`, `examples/lastmile-transfer-delivery.order-1024.yaml`

## 중계 운행과 환적 방식
중계 운행은 배송로봇 → 중계거점 → PBV 간선 → 중계거점 → 배송로봇처럼 거점에서 물품을 넘겨 여러 이동체가 이어 나르는 운행입니다.
환적 방식은 4종입니다(`spec/schema/common.schema.json`의 `transferMethod`).

| 값 | 환적 방식 | 거점에 필요한 것 |
|---|---|---|
| `staffManual` | 현장요원 수작업: DR → 현장요원 → PBV → 현장요원 → DR | `staffHours` |
| `lockerVia` | 무인보관함 경유: DR → 무인보관함 → 현장요원 → PBV | `staffHours`, `lockers` |
| `robotBoarding` | 로봇 탑승: 배송로봇이 물품을 실은 채 PBV에 타고 내림 | — |
| `direct` | 직접 환적: PBV와 배송로봇이 사람 없이 주고받음 | — |

- 중계거점마다 쓸 수 있는 방식을 `methods`에 적습니다. 무인보관함은 `YAML/lockers/`에 따로 두고 거점의 `lockers`로 연결합니다.
- 중계 템플릿은 `metadata.transferMethod`에 자기 환적 방식을 적고, 중계거점을 고르는 `relayHubRef` 입력을 둡니다. 거점마다 방식이 다르면 입력에 `transferMethod`를 따로 적습니다(무인보관함 경유의 도착지 거점은 `staffManual`).
  주문이 고른 거점이 그 방식을 지원하지 않거나, 고른 무인보관함이 그 거점에 연결되어 있지 않으면 검증에서 걸립니다.

## 주문에서 템플릿 정하기
주문(MissionSpec)은 다음 둘 중 하나를 씁니다.

```yaml
# 1) 템플릿 직접 지정: 엔진은 이 템플릿대로만 수행
template: { name: relay-staff-delivery, version: "0.1.0" }

# 2) 엔진이 고름: 서비스 유형(과 환적 방식)만 지정
service:
  types: [parcel-delivery, transfer-delivery]   # 단독 배송과 연계 배송 중에서
  transferMethods: [staffManual, lockerVia]   # 연계면 이 방식만 (생략하면 전부)
```

- `service`를 쓰면 `types`에 속한 템플릿(이름마다 최신 버전) 가운데 `params`로 수행할 수 있는 것이 후보가 되고, 엔진이 거리, 기한, 가용 장치, 거점 상태를 보고 고릅니다.
- 검증은 후보가 하나 이상 있는지, 각 파라미터가 어느 후보 템플릿에든 있는지, 하나 이상의 후보가 그 `params`로 통과하는지 봅니다. 일부 후보에만 있는 파라미터(예: 단독 배송의 `base`)는 다른 후보에서 무시됩니다.
- 예시: `examples/parcel-delivery.order-2004-engine-selects.yaml`, `examples/parcel-delivery.order-2005-methods.yaml`

## 작성 규칙
- 태스크에는 장치 id를 쓰지 않습니다. 요구 능력(`requires`)과 제약(`constraints`)만 씁니다.
- 선후는 `after`, 이기종 에이전트 간 만남은 `sync`, 같은 차량 유지는 `assign.sameAgentAs`로 씁니다.
- 예외 규칙은 `exceptions`에 재계획 이벤트 5종(`agentFailure`, `deadlineRisk`, `oddViolation`, `pathBlocked`, `operatorRequest`)별로 씁니다.
  규칙이 없는 이벤트가 오면 엔진은 임무를 보류하고 운영자에게 이관합니다.
  (보고서 예시의 `on:`은 YAML 1.1에서 `true`로 읽히는 문제가 있어 `exceptions`로 바꿨습니다.)
- `version`은 `"0.1.0"`처럼 따옴표로 감싼 문자열입니다.
- 값 참조는 `${inputs.route}`처럼 씁니다. 실행 시점 변수: `${route.*}`(노선 파일), `${stop.*}`(정류장), `${trip.index}`, `${trip.departureTime}`, `${vehicle.index}`, `${agent.home}`(에이전트 소속 거점·차고지), `${relayHubs.*}`·`${lockers.*}`(엔진의 거점·보관함 선택).
- `replicas`는 태스크 흐름 전체를 N개(예: 차량 수) 병렬 복제하고, 태스크의 `repeat`는 회차를 반복하며 복제본에 순서대로 나눠 배정합니다(k번째 회차 → k mod N).
- 예외 규칙 단계는 위에서부터 실행하고, `when: previousFailed` 단계는 바로 앞 단계가 실패했을 때만 실행합니다.

## 상태 어휘 (`spec/schema/common.schema.json`)
- 임무: Created(접수) → Planned(계획) → Running(실행 중) → Completed(완료), 문제 시 Suspended(보류, 안전 대기) → Replanning(재계획) 또는 재개, 그리고 Failed / Cancelled
- 태스크: Waiting(대기), Assigned(할당), Running(실행 중), Completed(완료), Failed(실패)

## 검증
```bash
pip install -r tools/requirements.txt
python tools/validate.py                         # routes/, lockers/, relay-hubs/, templates/, examples/ 전체
python tools/validate.py --expect-fail tests/invalid   # 잘못된 예시가 모두 걸러지는지
```
PR마다 GitHub Actions에서 같은 검증이 돌아갑니다.

## 저작 도구
`tools/editor/mission-editor.html`을 Chrome이나 Edge에서 열면 템플릿, 주문, 노선, 중계거점, 무인보관함 파일을 폼과 태스크 흐름 그래프로 편집하고 바로 검증할 수 있습니다.
저장소 폴더를 열면 파일을 그 자리에 저장합니다. 자세한 사용법은 [tools/editor/README.md](tools/editor/README.md)에 있습니다.

## 서비스 에디터 (PBV·DRT·배송로봇·연계)
`scenario-editor/`는 PBV 노선 서비스, 호출형 DRT, 배송로봇 배송, PBV 화물, 연계 배송을 서비스별로 단계를 따라 설정하고, 차량·로봇과 ODD 구역을 등록해 서비스에 할당하는 웹 에디터입니다.
- 바로 열기: https://saint4723.github.io/Mission/service-editor/ (서버 없이 브라우저에서 동작, 저장은 내려받기 또는 Chrome·Edge의 폴더 열기)
- 로컬 실행: IntelliJ에서 `scenario-editor` 폴더를 열어 `server > Tasks > application > bootRun` (저장소 폴더에 바로 저장, 서술로 PBV 노선 만들기)

자세한 사용법은 [scenario-editor/README.md](scenario-editor/README.md)에 있습니다. ODD 구역(`odd/`), 차량 등록(`fleet/`), 서비스 설정(`services/`), 할당(`assignments/`) 파일 형식도 거기에 정리했습니다.

## 플랫폼 서버
`YAML/road-network/`(없으면 최상위 `road-network/`)는 이동 시간 계산에 쓰는 세종 시내 길망입니다(© OpenStreetMap contributors, Overture Maps Foundation, ODbL).

`mobility-ops/`는 `YAML/`의 설정을 읽어 임무를 만들고 가상 차량으로 운행하는 플랫폼 서버입니다. 실행 방법은 [mobility-ops/README.md](mobility-ops/README.md)에 있습니다.

`ops-3d/`는 플랫폼 서버의 운행을 웹 3D 지도로 보는 앱입니다(보기 전용). 실행 방법은 [ops-3d/README.md](ops-3d/README.md)에 있습니다.

VS Code에서는 [YAML 확장](https://marketplace.visualstudio.com/items?itemName=redhat.vscode-yaml)을 설치하면 `.vscode/settings.json`의 스키마 연결로 자동완성과 오류 표시가 됩니다.
