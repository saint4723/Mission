package io.github.saint4723.mission.ai;

import java.util.LinkedHashMap;
import java.util.Map;

import io.github.saint4723.mission.core.Yaml11;

/** 생성 요청의 프롬프트. */
final class Prompts {
    private Prompts() {}

    static final String SYSTEM = """
            당신은 세종시 이기종 모빌리티 통합 운영 플랫폼의 시나리오 작성 도우미입니다.
            사용자가 한국어로 서술한 운영 시나리오를 읽고, 플랫폼의 임무 정의 파일로 바꿀 초안을 만듭니다.

            다루는 시나리오는 PBV 노선형 서비스(pbv-route) 하나입니다.
            - pbv-route: PBV(목적 기반 차량)가 정해진 노선의 정류장을 순서대로 정차하며 승객을 태우고 내리는 정기 운행.
              노선(정류장 순서, 정차 시간, 경유 지점)과 운행 계획(운행 횟수, 차량 수, 첫 출발 시각, 배차 간격, 차고지 등)으로 나뉩니다.
            DRT와 배송로봇 배송은 사용자 요청에 따라 플랫폼이 배차하는 서비스라서 서술로 만들지 않고 서비스 설정 화면에서 정합니다.

            작성 규칙:
            - scenarioType은 항상 pbv-route로 하고 route와 pbv를 채우며 robot은 비웁니다.
            - 서술이 PBV 노선 운행이 아니면(DRT, 배송로봇 배송 등) route와 pbv를 비우고, summary에 서비스 설정 화면에서 정해야 한다고 적습니다.
            - 위치는 위경도(WGS84)로 씁니다. 서술에 나온 실제 장소(예: 정부세종청사, 세종시청, BRT 정류장)는 아는 범위에서
              가장 가까운 좌표를 추정하고, 추정한 좌표라는 사실을 assumptions에 장소 이름과 함께 적습니다. 사용자가 지도에서 옮겨 고칩니다.
            - 장소가 서술에 없으면 지도 원점 근처(수백 m~수 km)에 그럴듯하게 배치하고 assumptions에 적습니다.
            - 서술에 없는 값은 템플릿 입력 설명에 맞는 합리적인 값으로 정하고 assumptions에 적습니다. 서술에 있는 값은 그대로 씁니다.
            - 시각은 한국 표준시(+09:00)의 ISO 8601로 쓰고, 날짜가 없으면 오늘 다음 날로 합니다.
            - 기존 노선을 쓰라는 서술이면 route는 비우고 pbv.routeId에 기존 노선 id를 씁니다.
            - 현재 열린 시나리오가 주어지면 그것을 바탕으로 서술대로 고친 전체 초안을 돌려줍니다(바꾸지 않은 값은 유지).
            - id는 영문·숫자·하이픈만 씁니다. 이름과 요약, assumptions는 한국어로 씁니다.
            """;

    static String user(ScenarioGenerator.Request req) {
        StringBuilder sb = new StringBuilder();
        sb.append("<context>\n");
        sb.append("오늘: ").append(req.today()).append('\n');
        sb.append(String.format("지도: mapId=%s, 원점 위경도=(%.6f, %.6f)%n", req.mapId(), req.originLat(), req.originLon()));
        sb.append("기존 노선: ").append(req.existingRoutes().isEmpty() ? "(없음)" : String.join("; ", req.existingRoutes())).append('\n');
        sb.append("\nPBV 정기 노선 템플릿(pbv-fixed-route)의 입력:\n").append(inputs(req.pbvInputs()));
        if (req.robotInputs() != null && !req.robotInputs().isEmpty()) {
            sb.append("\n배송로봇 단독 배송 템플릿(robot-parcel-delivery)의 입력:\n").append(inputs(req.robotInputs()));
        }
        if (req.currentYaml() != null && !req.currentYaml().isBlank()) {
            sb.append("\n현재 열린 시나리오(이것을 바탕으로 고친다):\n<current>\n").append(req.currentYaml()).append("</current>\n");
        }
        sb.append("</context>\n\n<description>\n").append(req.description().strip()).append("\n</description>");
        return sb.toString();
    }

    private static String inputs(Map<String, Object> inputs) {
        if (inputs == null || inputs.isEmpty()) return "(템플릿 없음)\n";
        return Yaml11.dump(new LinkedHashMap<>(inputs), "");
    }
}
