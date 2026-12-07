# Mission: 선언적 임무 정의 파일

이기종 다중 모빌리티 통합 운영 플랫폼의 **임무 정의 파일** 문법과 예시입니다.
보고서 3.3절(임무 명세 모델)의 4계층 구조와 YAML 예시를 출발점으로 합니다.

| 계층 | 파일 | 작성 주체 | 위치 |
|---|---|---|---|
| 임무 템플릿 (MissionTemplate) | 서비스 유형별 표준 흐름, 요구 능력, 예외 규칙 | 서비스 설계자 | `templates/` |
| 임무 명세 (MissionSpec) | 템플릿 + 요청별 파라미터 (개별 주문) | 시민, 사업자, 운영자, 스케줄러 | `examples/` |
| 태스크 | 템플릿의 `tasks` 항목. 실행 엔진이 분해·할당 | 실행 엔진 | 템플릿 안 |
| 액션 | 태스크의 `actions`. VDA 5050 order로 변환 | 상호운용성 계층 | 템플릿 안 |

문법은 JSON Schema(`spec/schema/`)로 정의하고 `tools/validate.py`로 검증합니다.

## 대상 임무 (작성 순서)
1. PBV 정기 노선 운행: `templates/pbv-fixed-route.yaml` (초안 v0.1.0)
2. 실외배송로봇 단독 배송 (예정)
3. 라스트마일 환적 배송 (예정)

## 작성 규칙
- 태스크에는 장치 id를 쓰지 않습니다. 요구 능력(`requires`)과 제약(`constraints`)만 씁니다.
- 선후는 `after`, 이기종 에이전트 간 만남은 `sync`, 같은 차량 유지는 `assign.sameAgentAs`로 씁니다.
- 예외 규칙은 `exceptions`에 재계획 이벤트 5종(`agentFailure`, `deadlineRisk`, `oddViolation`, `pathBlocked`, `operatorRequest`)별로 씁니다.
  규칙이 없는 이벤트가 오면 엔진은 임무를 보류하고 운영자에게 이관합니다.
  (보고서 예시의 `on:`은 YAML 1.1에서 `true`로 읽히는 문제가 있어 `exceptions`로 바꿨습니다.)
- `version`은 `"0.1.0"`처럼 따옴표로 감싼 문자열입니다.
- 값 참조는 `${inputs.route}`처럼 씁니다.

## 상태 어휘 (`spec/schema/common.schema.json`)
- 임무: Created(접수) → Planned(계획) → Running(실행 중) → Completed(완료), 문제 시 Suspended(보류, 안전 대기) → Replanning(재계획) 또는 재개, 그리고 Failed / Cancelled
- 태스크: Waiting(대기), Assigned(할당), Running(실행 중), Completed(완료), Failed(실패)

## 검증
```bash
pip install -r tools/requirements.txt
python tools/validate.py                         # templates/, examples/ 전체
python tools/validate.py --expect-fail tests/invalid   # 잘못된 예시가 모두 걸러지는지
```
PR마다 GitHub Actions에서 같은 검증이 돌아갑니다.
