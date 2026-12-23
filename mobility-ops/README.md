# mobility-ops: 통합 운영 플랫폼 서버

서비스 에디터가 저장한 설정 파일(`YAML/`)과 임무 템플릿(`templates/`)을 읽어 임무를 만들고, 차량을 골라 실행하고, 관제 화면에 보여 주는 Spring Boot 앱입니다.
첫 단계에서는 **PBV 노선 서비스를 가상 차량으로** 운행합니다. 호출형, 배송로봇, 연계 서비스와 실제 차량 연동은 다음 단계입니다.

## 실행
JDK 25가 있으면 됩니다. PostgreSQL은 앱에 들어 있어 따로 설치하지 않습니다.

- Eclipse: `File > Import > Existing Gradle Project`로 `mobility-ops` 폴더를 열고, Gradle Tasks에서 `application > bootRun`
- 명령줄(Windows): `gradlew.bat bootRun`

http://localhost:8080 을 열면 관제 화면이 나옵니다. 서비스 에디터(8765)와 함께 띄울 수 있습니다.

- **설정 다시 읽기**: 에디터에서 파일을 저장한 뒤 누릅니다. 이미 시작한 임무는 시작할 때의 설정으로 끝까지 갑니다. 파일에 오류가 있으면 이전 설정을 그대로 쓰고 오류를 화면에 보여 줍니다.
- **처음부터 다시**: 고른 날짜와 시각(한국 시각)부터 가상 시계를 새로 시작합니다. 배정표의 기간 안에 있는 날짜여야 임무가 생깁니다.
- **고장 내기 / 수리**: 가상 차량의 고장을 시험합니다. 템플릿의 `agentFailure` 규칙대로 대체 차량을 찾고, 없으면 남은 회차를 다른 차량에 나눕니다.

## 모듈
| 패키지 | 하는 일 |
|---|---|
| `config` | 설정 파일을 읽고 검증. `scenario-editor/mission-core`의 소스를 함께 쓴다 |
| `mission` | 시간표와 배정표로 그날의 임무를 만들고, 템플릿을 태스크와 단계로 펼친다 |
| `engine` | 임무·태스크 상태, 주문, 예외 규칙 |
| `assign` | 차량 할당. `Allocator`를 구현해 다른 알고리즘으로 바꾼다. 지금은 가장 가까운 빈 차량 |
| `fleet` | 차량 현황과 후보 추리기(능력, 정원, 배터리, ODD) |
| `link` | 차량 연동. 공통 주문·상태 메시지와 시뮬레이터. 실제 차량은 `VehicleLink`를 구현한다 |
| `event`, `store` | 이벤트 기록(추가만 가능), 임무·차량·시계 저장 |
| `web` | 관제 화면이 부르는 API |

`PlatformService`가 1초 단위로 시계를 보내며 시뮬레이터, 임무 생성, 엔진, 저장을 차례로 부릅니다.

## 데이터베이스
기본은 내장 PostgreSQL이고 데이터는 사용자 폴더의 `.mobility-ops/pgdata`에 남습니다. 서버를 껐다 켜면 하던 임무를 이어 갑니다.
따로 설치한 PostgreSQL을 쓰려면 이렇게 실행합니다.

```
gradlew.bat bootRun --args="--mobility.db.mode=external --spring.datasource.url=jdbc:postgresql://localhost/ops --spring.datasource.username=ops --spring.datasource.password=..."
```

PostGIS는 구역을 DB에서 계산하는 단계(호출형, 배송로봇)에서 붙입니다. 내장 PostgreSQL에는 PostGIS가 없으므로 그때부터는 external을 써야 합니다.

## 지금의 한계
- 이동 시간은 정류장 사이 직선 거리와 평균 속도(제한 속도의 60%)로 어림합니다. 도로망은 쓰지 않습니다.
- 예외 규칙 가운데 차량 고장, 지연 예상, 운영자 보류만 실제로 일어납니다. ODD 이탈과 경로 차단은 알려 줄 정보원이 아직 없습니다.
- 로그인이 없어 이 컴퓨터(127.0.0.1)에서만 열립니다.

## 시험
`gradlew.bat test`: 예시 노선의 하루 운행, 여러 시점의 고장, 대체 차량, 수리, 보류·취소, 재시작, 설정 오류를 확인합니다.
