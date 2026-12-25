# 서비스 에디터 (PBV·DRT·배송로봇·연계)

PBV 노선 서비스, 호출형 DRT, 배송로봇 배송, PBV와 배송로봇의 연계 배송을 서비스별로 단계를 따라 설정하고, 차량·로봇을 등록해 서비스에 할당하는 에디터입니다.
할당된 차량을 요청에 맞춰 실시간으로 배차하는 일은 통합 운영 플랫폼이 합니다.

위 메뉴는 다음과 같습니다.

| 메뉴 | 다루는 파일 | 하는 일 |
|---|---|---|
| 서비스 | `services/*.yaml` | 첫 화면. 서비스 카드(상태: 설정 완료, 차량 미할당, 확인 필요)와 **새 서비스 만들기**. 서비스마다 5단계로 설정 |
| 노선 | `routes/*.yaml` | 지도에서 정류장·경유 지점을 찍어 노선을 그림. 노선은 따로 저장하고 여러 PBV 노선 서비스가 다시 씀 |
| 차량·로봇 | `fleet/*.yaml` | 모든 차량 파일을 한 화면에 보여 줌(파일이 여러 개면 **하나로 합치기**). 차고지·로봇 거점(지도), 차량·로봇의 종류, 능력, 정원·적재, 소속 거점, **운행할 수 있는 ODD** |
| ODD | `odd/*.yaml` | ODD 구역 정의: 지도 구역, 도로 종류, 제한 속도, 시간대, 날씨, 보도 폭·경사 |
| 중계거점 | `YAML/relay-hubs/*.yaml`, `YAML/lockers/*.yaml` | 연계 배송의 중계거점과 무인보관함을 한 지도에서 추가·이동·수정. 환적 방식, 현장요원 근무 시간, 거점과 보관함 잇기, 칸 크기·개수 |
| 배정표 | `assignments/*.yaml` | 기간 안의 모든 배정과 차량별 하루 배정표 |
| 파일 | 위 전부 | 파일 목록, YAML 원문, 검증 결과 (고급) |

서비스 단계 (왼쪽은 지도, 오른쪽은 그 단계의 입력만):

| 유형 | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| PBV 노선 | 노선 고르기·서비스 ODD | 요일별 첫차·막차, 배차 간격 | 최소 정원·배터리, 차고지, 정차 시간 | 차량 할당 | 확인·저장 |
| 호출형 DRT | 운행 구역·정차 금지 구역·서비스 ODD | 운영 시간 | 최대 대기, 요청당 최대 인원, 사전 예약 | 차량 할당 | 확인·저장 |
| 배송로봇 | 배송 구역·거점·서비스 ODD | 운영 시간 | 수령인 인증, 부재 시 대기, 화물 | 로봇 할당 | 확인·저장 |
| 연계 배송 | 배송 구역·중계거점·서비스 ODD | 운영 시간 | 환적 방식, 수령인 인증, 부재 시 대기, 화물 | PBV와 로봇 할당 | 확인·저장 |

차량 할당 단계에서는 차량마다 ODD 불일치(서비스가 요구하는 구역·시간대·날씨를 차량이 못 덮음), 정원 부족(PBV 노선은 최소 정원, 호출형은 요청당 최대 인원), 다른 배정과의 시간 겹침을 바로 보여 줍니다.

PBV 노선 서비스는 배차 간격을 정하면 **필요한 차량 수**를 알려 줍니다. 노선을 도로(`road-network/`)로 한 번 도는 시간에 정차 시간을 더해 배차 간격으로 나눈 값이고, 플랫폼 서버와 같은 계산입니다. 배정한 차량이 모자라면 요일과 출발 시각마다 몇 대가 모자라는지, 그 대수로 가능한 배차 간격은 몇 분인지 보여 주고 서비스 목록에도 표시합니다. ODD, 정원, 능력이 맞지 않는 차량은 세지 않습니다. 저장을 막지는 않습니다.

차고지와 로봇 거점은 지도나 목록에서 고릅니다. 목록에는 첫 정류장(배송로봇은 배송 구역 가운데)까지의 직선거리와 소속 차량이 보이고, 가까운 곳이 위에 옵니다. PBV 노선에서 "차량마다 자기 소속 차고지"를 고르면 배정한 차량의 실제 차고지를 보여 줍니다. 목록의 ‘고치기’나 지도에서 우클릭하면 ‘차량·로봇’ 화면의 그 거점으로 갑니다. 새 차고지도 그 자리에서 지도에 찍어 추가할 수 있고, 서비스를 저장할 때 차량 등록 파일에 함께 저장됩니다.

연계 배송은 등록된 중계거점(`YAML/relay-hubs/`) 중에서 고릅니다. 고른 거점의 차도·보도 구역이 서비스 ODD에 없으면 넣도록 제안하고, 거점이 모자라 쓸 수 없는 환적 방식과 배정한 차량으로 할 수 없는 환적 방식을 알려 줍니다. 중계거점과 무인보관함은 ‘중계거점’ 메뉴에서 추가하고 고칩니다. 서비스나 다른 거점이 쓰고 있는 항목은 먼저 빼야 지울 수 있고, id를 바꾸면 쓰는 곳도 함께 바뀝니다. 배송로봇이 출발하는 로봇 거점은 ‘차량·로봇’에 따로 있습니다. 중계거점을 옮기면 150m 안에 있던 로봇 거점도 같은 거리만큼 옮길지 묻습니다.

중계거점과 무인보관함은 플랫폼 서버처럼 `YAML/` 쪽을 먼저 읽습니다. 저장소 최상위 `relay-hubs/`, `lockers/`에 같은 문서 id의 파일이 있고 내용이 다르면 알려 주고, 그 내용을 가져올 수 있습니다.

**PBV 노선과 호출형 DRT의 차이**: 노선형은 승객이 없어도 정해진 노선을 시간표대로 돌고 여러 승객이 함께 탑니다. 호출형(`serviceType: drt`)은 요청이 없으면 차량이 대기하다가, 호출한 한 팀만 태워 운행 구역 안의 요청 지점에서 목적지 문 앞까지 갑니다(합승·우회 없음). 교차로·버스 정류장처럼 세울 수 없는 곳은 정차 금지 구역으로 그려 두면 플랫폼이 가장 가까운 정차 가능 지점으로 안내합니다.
id, 템플릿, 파일 경로는 확인 단계의 **고급 설정**에 있습니다.

## 여는 방법

### 1) 브라우저에서 바로 (설치 없음)
https://saint4723.github.io/Mission/service-editor/

- 저장소의 예시 파일이 열립니다. 저장은 **내려받기**로 하고, 받은 파일을 저장소의 같은 경로에 넣습니다.
- Chrome·Edge에서는 **저장소 폴더 열기**로 내 컴퓨터의 `Mission` 폴더를 고르면 그 폴더에 바로 저장합니다.
- 서술로 만들기는 API 키를 공개 페이지에 둘 수 없어서 이 방식에서는 쓸 수 없습니다.
- `main`에 병합될 때마다 GitHub Actions(`.github/workflows/pages.yml`)가 다시 배포합니다.

### 2) 로컬 서버 (Spring Boot)
저장소 폴더를 서버가 직접 읽고 저장하며, 서술로 만들기를 쓸 수 있습니다. JDK 25가 필요하고 Node는 Gradle이 내려받습니다.

- **IntelliJ IDEA**: `scenario-editor` 폴더를 열고 Gradle 창에서 `server > Tasks > application > bootRun`. 브라우저가 http://localhost:8765/ 로 열립니다.
- **명령줄**: `scenario-editor`에서 `./gradlew :server:bootRun` (Windows는 `gradlew.bat :server:bootRun`).
- **jar 하나로**: `./gradlew :server:bootJar` 후 `java -jar server/build/libs/service-editor.jar --editor.repo=C:\work\Mission`
  (`--editor.repo`를 빼면 실행한 폴더에서 위로 올라가며 `spec/schema/`가 있는 폴더를 찾습니다).

통합 운영 플랫폼의 관제 화면에서도 켜고 고칠 항목을 바로 열 수 있습니다(주소의 `#open=YAML/services/<파일>.yaml`).
거꾸로 에디터의 `시뮬레이션`을 누르면 저장한 설정을 플랫폼의 시뮬레이션 화면에서 바로 돌려 봅니다. 플랫폼 주소는 `editor.platform-url`(기본 http://localhost:8080)입니다.

서버는 이 컴퓨터(127.0.0.1)에서만 열리고, 포트는 mobility-ops 플랫폼(8080)과 겹치지 않게 8765입니다. 설정은 `server/src/main/resources/application.yaml`.
저장은 `routes/ examples/ odd/ fleet/ services/ assignments/ relay-hubs/ lockers/` 폴더와 `YAML/` 아래의 같은 폴더(`examples/` 제외)의 `.yaml`에만 합니다. 템플릿은 저작 도구(`tools/editor/`)에서 고칩니다.

### 서술로 만들기 (PBV 노선만)
로컬 서버에서 **서술로 만들기**를 누르고 노선과 운행 시간표를 글로 적으면 Claude(`claude-opus-5-5`)가 노선과 운행 계획 초안을 만들고, 에디터가 운행 계획을 반복 운행하는 PBV 노선 서비스로 바꿔 단계별 설정을 엽니다.
좌표는 추정값이라 노선 화면에서 확인하고 옮긴 뒤 저장합니다. 호출형 DRT·배송로봇은 요청형이라 서비스 단계에서 직접 정합니다.

인증은 둘 중 하나로 합니다.
1. 터미널에서 `ant auth login` (Claude Console 계정으로 브라우저 로그인, 키를 만들 필요 없음)
2. 환경 변수 `ANTHROPIC_API_KEY` 또는 `--editor.anthropic-api-key=...`

## 지도
배경 지도는 OpenStreetMap 표준 타일입니다. 파일의 위치는 `{mapId, x, y}`(미터, x 동쪽·y 북쪽)이고, 지도마다 원점(x=0, y=0)의 위경도를 정해 변환합니다.
원점은 파일에 위경도가 함께 적힌 위치가 있으면 거기서 구하고, 없으면 세종시청(36.4801, 127.2890)을 씁니다. 지도 아래 원점 표시를 눌러 바꿀 수 있고 브라우저에 기억합니다.
지도에서 찍거나 옮긴 위치에는 `lat`, `lon`도 함께 저장합니다.

조작: 지도를 누르면 추가, 점을 끌면 이동, 점을 우클릭하면 삭제. Ctrl+Z 되돌리기, Ctrl+S 저장. 아래 **YAML** 탭에서 원문을 직접 고칠 수도 있습니다.
폼으로 고치면 파일 맨 위 주석은 남고 중간 주석은 사라집니다.

## 새 파일 형식
스키마는 `spec/schema/odd-zones.schema.json`, `fleet.schema.json`, `service-config.schema.json`, `assignment.schema.json`. 예시는 `odd/sejong-odd.yaml`, `fleet/sejong-fleet.yaml`, `services/`, `assignments/weekday-2027-03.yaml`.

- **PBV 노선 서비스** (`serviceType: pbv-route`): `pbvRoute`에 노선 id, 배차 간격, 최소 정원·배터리, 차고지. `hours`의 `from`·`to`는 첫차·막차 출발 시각. 플랫폼이 날마다 이 설정으로 운행 임무(`pbv-fixed-route`)를 만듭니다. `examples/pbv-fixed-route.*.yaml` 같은 1회성 운행 계획(주문)은 그대로 쓸 수 있습니다.
- **ODD 구역** (`kind: OddZoneSet`, `odd/`): 구역마다 지도 다각형, 도로 종류(일반 도로, 버스 전용 도로, 보도, 횡단보도), 제한 속도, 허용 시간대(주간·야간), 허용 날씨(맑음·비·눈·안개), 보도 폭·경사.
- **서비스 ODD** (`odd: {zones, timeOfDay, weather}`): 서비스가 운행해야 하는 구역·시간대·날씨.
- **차량 ODD** (`odd: {zones, timeOfDay, weather, maxSpeedKph, minSidewalkWidthM, maxSlopePct}`): 차량이 운행할 수 있는 조건. 시간대·날씨를 비우면 제한 없음.
- **호출형 DRT** (`serviceType: drt`, `drt` 블록): `maxWaitMin`(필수), `boardingWaitMin`(승객이 나오지 않을 때 기다리는 시간, 기본 5분), `maxPartySize`, `advanceBookingMin`, `noStopZones[{id, name, area}]`. 가상 정류장·우회 시간(`virtualStops`, `pickupMode`, `maxDetourMin`)은 합승을 하지 않으므로 없앴습니다.
- **할당**: `pbvRoute` 항목의 `ref`는 노선 id가 아니라 PBV 노선 서비스 id입니다. 차량 ODD가 서비스 ODD를 덮지 못하면 검증 오류입니다.
호출 1건(한 팀)을 임무로 만드는 템플릿은 `templates/drt-trip.yaml` 0.3.0(serviceType `demand-responsive`).

의미 검증(스키마로 표현하기 어려운 규칙)은 `tools/service_rules.py`와 `web/src/rules.js`가 같은 규칙을 씁니다. 한쪽을 고치면 다른 쪽도 고치고 `web`에서 `npm test`로 두 검증기의 판정이 같은지 확인합니다.

## 구성
| 모듈 | 내용 |
|---|---|
| `web` | 웹 화면 (Preact + Vite + Leaflet). 서버가 있으면 서버로, 없으면 브라우저 단독으로 동작 |
| `server` | Spring Boot 4 로컬 서버. 웹 화면을 띄우고 `/api/files`(읽기·저장), `/api/schemas`, `/api/generate`(서술 생성) 제공 |
| `mission-core` | 임무 정의 파일 읽기·쓰기·스키마 검증 (플랫폼에서도 재사용) |
| `scenario-ai` | 서술 → PBV 노선·운행 계획 초안 (Claude API 구조화 출력) |

웹 화면만 고칠 때는 `web`에서 `npm install` 후 `npm run dev`(http://localhost:5173, `/api`는 8765 서버로 넘김).
