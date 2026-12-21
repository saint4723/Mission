package io.github.saint4723.mission.ai;

import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/**
 * Claude가 서술을 읽고 돌려주는 시나리오 초안 (구조화 출력 스키마).
 * 위치는 위경도로 받고, 에디터가 지도 좌표(mapId, x, y)로 바꾼다.
 */
public record ScenarioDraft(
        @JsonPropertyDescription("pbv-route(PBV 정기 노선 운행) 또는 robot-delivery(실외 배송로봇 단독 배송)")
        String scenarioType,
        @JsonPropertyDescription("만든 시나리오 한두 문장 요약 (한국어)")
        String summary,
        @JsonPropertyDescription("pbv-route일 때 새로 만들 노선. 기존 노선을 그대로 쓰면 비운다")
        Optional<RouteDraft> route,
        @JsonPropertyDescription("pbv-route일 때 운행 주문")
        Optional<PbvDraft> pbv,
        @JsonPropertyDescription("robot-delivery일 때 배송 주문")
        Optional<RobotDraft> robot,
        @JsonPropertyDescription("서술에 없어 직접 정한 값과 추정한 좌표 목록 (한국어, 항목마다 한 문장)")
        List<String> assumptions) {

    public record Place(
            @JsonPropertyDescription("장소 이름 (한국어)") String name,
            @JsonPropertyDescription("위도 (WGS84)") double lat,
            @JsonPropertyDescription("경도 (WGS84)") double lon) {}

    public record StopDraft(
            @JsonPropertyDescription("정류장 id, 영문·숫자 (예: S01)") String id,
            @JsonPropertyDescription("정류장 이름 (한국어)") String name,
            double lat,
            double lon,
            @JsonPropertyDescription("정차 시간(초). 노선 기본값을 쓰면 비운다") Optional<Integer> dwellSec,
            @JsonPropertyDescription("이 정류장에서 다음 정류장까지 반드시 지나는 경유 지점") List<Place> via) {}

    public record RouteDraft(
            @JsonPropertyDescription("노선 id, 영문 소문자·숫자·하이픈 (예: route-sejong-01)") String id,
            @JsonPropertyDescription("노선 이름 (한국어)") String title,
            String description,
            @JsonPropertyDescription("one-way, round-trip(왕복, 1회차=왕복 1회), loop(순환) 중 하나") String shape,
            @JsonPropertyDescription("노선이 속하는 ODD 구역 id (모르면 road-zone)") String odd,
            @JsonPropertyDescription("정류장 기본 정차 시간(초)") int defaultDwellSec,
            @JsonPropertyDescription("정류장, 운행 순서대로 2개 이상") List<StopDraft> stops) {}

    public record PbvDraft(
            @JsonPropertyDescription("임무 id, 영문·숫자·하이픈 (예: PBV-SJ01-20270302-AM)") String missionId,
            @JsonPropertyDescription("운행할 노선 id. 새 노선이면 route.id와 같게") String routeId,
            @JsonPropertyDescription("운행 횟수(회차 수)") int tripCount,
            @JsonPropertyDescription("투입 차량 수") int vehicleCount,
            @JsonPropertyDescription("첫 회차 출발 시각, ISO 8601 (예: 2027-03-02T07:00:00+09:00)") String firstDepartureTime,
            @JsonPropertyDescription("배차 간격(분)") double headwayMin,
            @JsonPropertyDescription("차고지") Place depot,
            @JsonPropertyDescription("투입 차량의 최소 승객 정원") int minPassengerCapacity,
            @JsonPropertyDescription("출발 전 최소 배터리 잔량(%)") int minBatteryPct,
            @JsonPropertyDescription("우선순위 1(가장 높음)~9, 보통 5") int priority) {}

    public record RobotDraft(
            @JsonPropertyDescription("주문 id, 영문·숫자·하이픈 (예: ORD-2001)") String missionId,
            @JsonPropertyDescription("화물을 싣는 곳") Place pickup,
            @JsonPropertyDescription("화물을 전달하는 곳 (건물 출입구 앞)") Place destination,
            @JsonPropertyDescription("배송 후 복귀할 로봇 거점") Place base,
            @JsonPropertyDescription("화물 무게(kg)") double parcelWeightKg,
            @JsonPropertyDescription("화물 크기 등급 S, M, L 중 하나") String parcelSize,
            boolean fragile,
            @JsonPropertyDescription("ambient, chilled, frozen 중 하나") String temperature,
            @JsonPropertyDescription("전달 완료 기한, ISO 8601 (예: 2027-03-02T14:00:00+09:00)") String deadline,
            @JsonPropertyDescription("수령인 인증 방식 pin 또는 qr") String handoverMethod,
            @JsonPropertyDescription("수령인 대기 시간(분), 기본 10") int handoverWaitMin,
            @JsonPropertyDescription("출발 전 최소 배터리 잔량(%)") int minBatteryPct,
            @JsonPropertyDescription("보도 ODD 구역 id (모르면 sidewalk-zone)") String oddZone,
            @JsonPropertyDescription("우선순위 1(가장 높음)~9, 보통 5") int priority) {}
}
