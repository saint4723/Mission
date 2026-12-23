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
| 환적 지점 목록 (TransferPointSet) | 환적 위치, 접근 ODD, 동시 환적 수, 운영 시간, 최대 화물 크기 | 운영자, 지도 담당 | `transfer-points/` |
| ODD 구역 (OddZoneSet) | 구역별 지도 다각형, 도로 종류, 제한 속도, 허용 시간대·날씨, 보도 폭·경사 | 운영자, 안전 담당 | `odd/` |
| 서비스 설정 (ServiceConfig) | PBV 노선 서비스(노선·시간표·배차 간격), 호출형 DRT(합승 없는 문 앞 운행), 배송로봇 배송의 운영 조건과 필요한 ODD | 서비스 운영자 | `services/` |
| 차량 등록 (Fleet), 할당 (Assignment) | 차량·로봇과 운행 가능한 ODD, 기간·요일·시간대별 서비스 배정 | 운영자 | `fleet/`, `assignments/` |

`routes/`, `odd/`, `fleet/`, `services/`, `assignments/`는 서비스 에디터의 저장 폴더인 `YAML/` 아래에 있습니다(예: `YAML/routes/`). 검사 도구는 저장소 최상위의 같은 이름 폴더도 함께 읽습니다.

문법은 JSON Schema(`spec/schema/`)로 정의하고 `tools/validate.py`로 검증합니다.

## 대상 임무 (작성 순서)
1. PBV 정기 노선 운행: `templates/pbv-fixed-route.yaml` (초안 v0.3.0)
   - 운행 횟수(`tripCount`), 투입 차량 수(`vehicleCount`), 첫 출발 시각, 배차 간격, 차고지, 최소 정원, 최소 배터리를 주문에서 지정
   - 차량마다 회송 → 배정된 회차 반복 운행 → 차고지 복귀
   - 예시 주문: `examples/pbv-fixed-route.weekday-am.yaml`, 예시 노선: `YAML/routes/route-demo-01.yaml`
2. 실외배송로봇 단독 배송: `templates/robot-parcel-delivery.yaml` (초안 v0.2.0)
   - 픽업지 이동 → 적재 → 수령지(건물 출입구 앞) 이동 → PIN 또는 QR 인증 후 전달 → 거점 복귀
   - 수령인이 10분 안에 나오지 않으면 픽업지로 반송, 1건 = 1임무
   - 예시 주문: `examples/robot-parcel-delivery.order-1024.yaml`
3. 라스트마일 환적 배송: `templates/lastmile-transfer-delivery.yaml` (초안 v0.2.0, 1차년도 관문 임무)
   - PBV: 허브 적재 → 환적 지점 운반 → 로봇에 넘김 → 차고지 복귀
   - 로봇: 환적 지점 이동 → PBV에서 받음 → 수령지 배송 → 수령인 인증 후 전달 → 거점 복귀
   - 환적은 PBV 태스크(transfer-out)와 로봇 태스크(transfer-in)를 `sync`로 묶음 (태스크 하나 = 에이전트 하나)
   - 환적 지점은 주문에서 id로 지정, 비우면 수령지에서 가장 가까운 사용 가능 지점 자동 선택 (`transfer-points/demo-area.yaml`)
   - 상대가 5분 안에 안 오면 재계획 후 운영자 이관, 수령인이 안 나오면 로봇 거점에 보관
   - 고장: 싣기 전이면 다른 차량에 재할당, 실은 뒤면 운영자 현장 회수
   - 예시 주문: `examples/lastmile-transfer-delivery.order-1024.yaml`

## 작성 규칙
- 태스크에는 장치 id를 쓰지 않습니다. 요구 능력(`requires`)과 제약(`constraints`)만 씁니다.
- 선후는 `after`, 이기종 에이전트 간 만남은 `sync`, 같은 차량 유지는 `assign.sameAgentAs`로 씁니다.
- 예외 규칙은 `exceptions`에 재계획 이벤트 5종(`agentFailure`, `deadlineRisk`, `oddViolation`, `pathBlocked`, `operatorRequest`)별로 씁니다.
  규칙이 없는 이벤트가 오면 엔진은 임무를 보류하고 운영자에게 이관합니다.
  (보고서 예시의 `on:`은 YAML 1.1에서 `true`로 읽히는 문제가 있어 `exceptions`로 바꿨습니다.)
- `version`은 `"0.1.0"`처럼 따옴표로 감싼 문자열입니다.
- 값 참조는 `${inputs.route}`처럼 씁니다. 실행 시점 변수: `${route.*}`(노선 파일), `${stop.*}`(정류장), `${trip.index}`, `${trip.departureTime}`, `${vehicle.index}`.
- `replicas`는 태스크 흐름 전체를 N개(예: 차량 수) 병렬 복제하고, 태스크의 `repeat`는 회차를 반복하며 복제본에 순서대로 나눠 배정합니다(k번째 회차 → k mod N).
- 예외 규칙 단계는 위에서부터 실행하고, `when: previousFailed` 단계는 바로 앞 단계가 실패했을 때만 실행합니다.

## 상태 어휘 (`spec/schema/common.schema.json`)
- 임무: Created(접수) → Planned(계획) → Running(실행 중) → Completed(완료), 문제 시 Suspended(보류, 안전 대기) → Replanning(재계획) 또는 재개, 그리고 Failed / Cancelled
- 태스크: Waiting(대기), Assigned(할당), Running(실행 중), Completed(완료), Failed(실패)

## 검증
```bash
pip install -r tools/requirements.txt
python tools/validate.py                         # routes/, transfer-points/, templates/, examples/ 전체
python tools/validate.py --expect-fail tests/invalid   # 잘못된 예시가 모두 걸러지는지
```
PR마다 GitHub Actions에서 같은 검증이 돌아갑니다.

## 저작 도구
`tools/editor/mission-editor.html`을 Chrome이나 Edge에서 열면 템플릿, 주문, 노선, 환적 지점 파일을 폼과 태스크 흐름 그래프로 편집하고 바로 검증할 수 있습니다.
저장소 폴더를 열면 파일을 그 자리에 저장합니다. 자세한 사용법은 [tools/editor/README.md](tools/editor/README.md)에 있습니다.

## 서비스 에디터 (PBV·DRT·배송로봇)
`scenario-editor/`는 PBV 노선 서비스, 호출형 DRT, 배송로봇 배송을 서비스별로 단계를 따라 설정하고, 차량·로봇과 ODD 구역을 등록해 서비스에 할당하는 웹 에디터입니다.
- 바로 열기: https://saint4723.github.io/Mission/service-editor/ (서버 없이 브라우저에서 동작, 저장은 내려받기 또는 Chrome·Edge의 폴더 열기)
- 로컬 실행: IntelliJ에서 `scenario-editor` 폴더를 열어 `server > Tasks > application > bootRun` (저장소 폴더에 바로 저장, 서술로 PBV 노선 만들기)

자세한 사용법은 [scenario-editor/README.md](scenario-editor/README.md)에 있습니다. ODD 구역(`odd/`), 차량 등록(`fleet/`), 서비스 설정(`services/`), 할당(`assignments/`) 파일 형식도 거기에 정리했습니다.

## 플랫폼 서버
`mobility-ops/`는 `YAML/`의 설정을 읽어 임무를 만들고 가상 차량으로 운행하는 플랫폼 서버입니다. 실행 방법은 [mobility-ops/README.md](mobility-ops/README.md)에 있습니다.

VS Code에서는 [YAML 확장](https://marketplace.visualstudio.com/items?itemName=redhat.vscode-yaml)을 설치하면 `.vscode/settings.json`의 스키마 연결로 자동완성과 오류 표시가 됩니다.
