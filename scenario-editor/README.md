# 서비스 에디터 (PBV·DRT·배송로봇)

PBV 노선형 서비스는 지도에서 계획하고, DRT·배송로봇 배송 같은 요청형 서비스는 설정만 하고, 차량·로봇을 등록해 서비스에 할당하는 에디터입니다.
할당된 차량을 요청에 맞춰 실시간으로 배차하는 일은 통합 운영 플랫폼이 합니다.

| 화면 | 만드는 파일 | 하는 일 |
|---|---|---|
| PBV 노선형 | `routes/*.yaml`, `examples/pbv-fixed-route.*.yaml` | 지도에서 정류장·경유 지점을 찍어 노선을 만들고, 운행 계획(회차, 차량 수, 첫 출발, 배차 간격, 차고지)을 정함. 서술로 초안 만들기 가능(로컬 실행 때만) |
| 요청형 서비스 | `services/*.yaml` (`serviceType: drt` 또는 `robot-delivery`) | 운영 구역(지도에서 다각형), 운영 시간, DRT는 가상 정류장·대기·우회 조건, 배송로봇은 배송 거점·화물·수령인 인증 |
| 차량·로봇 등록 | `fleet/*.yaml` | 차고지·로봇 거점(지도), 차량·로봇의 종류, 능력, 정원·적재, 소속 거점, VDA 5050 식별자 |
| 할당 | `assignments/*.yaml` | 기간 안에서 차량을 서비스에 요일·시간별로 배정. 차량 종류·능력이 서비스에 맞는지, 같은 차량이 같은 시간에 겹치는지 검사하고 차량별 하루 배정표를 보여 줌 |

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

서버는 이 컴퓨터(127.0.0.1)에서만 열리고, 포트는 mobility-ops 플랫폼(8080)과 겹치지 않게 8765입니다. 설정은 `server/src/main/resources/application.yaml`.
저장은 `routes/ examples/ fleet/ services/ assignments/` 폴더의 `.yaml`에만 합니다. 템플릿은 저작 도구(`tools/editor/`)에서 고칩니다.

### 서술로 만들기 (PBV 노선형만)
로컬 서버에서 **서술로 만들기**를 누르고 노선과 운행 계획을 글로 적으면 Claude(`claude-opus-5-5`)가 노선과 운행 계획 초안을 만듭니다.
좌표는 추정값이라 지도에서 확인하고 옮긴 뒤 저장합니다. DRT·배송로봇은 요청형이라 서비스 설정 화면에서 직접 정합니다.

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
스키마는 `spec/schema/fleet.schema.json`, `service-config.schema.json`, `assignment.schema.json`. 예시는 `fleet/sejong-fleet.yaml`, `services/`, `assignments/weekday-2027-03.yaml`.
DRT 요청 1건을 임무로 만드는 템플릿은 `templates/drt-trip.yaml`(serviceType `demand-responsive`).

의미 검증(스키마로 표현하기 어려운 규칙)은 `tools/service_rules.py`와 `web/src/rules.js`가 같은 규칙을 씁니다. 한쪽을 고치면 다른 쪽도 고치고 `web`에서 `npm test`로 두 검증기의 판정이 같은지 확인합니다.

## 구성
| 모듈 | 내용 |
|---|---|
| `web` | 웹 화면 (Preact + Vite + Leaflet). 서버가 있으면 서버로, 없으면 브라우저 단독으로 동작 |
| `server` | Spring Boot 4 로컬 서버. 웹 화면을 띄우고 `/api/files`(읽기·저장), `/api/schemas`, `/api/generate`(서술 생성) 제공 |
| `mission-core` | 임무 정의 파일 읽기·쓰기·스키마 검증 (플랫폼에서도 재사용) |
| `scenario-ai` | 서술 → PBV 노선·운행 계획 초안 (Claude API 구조화 출력) |

웹 화면만 고칠 때는 `web`에서 `npm install` 후 `npm run dev`(http://localhost:5173, `/api`는 8765 서버로 넘김).
