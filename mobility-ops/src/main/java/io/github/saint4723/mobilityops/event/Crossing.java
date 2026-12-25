package io.github.saint4723.mobilityops.event;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 운행 기록이 역할분담 문서의 어느 메시지에 해당하는지. 지금은 한 서버가 두 기관의 일을 모두 하므로 메시지가 실제로 오가지는 않고,
 * 기관마다 서버를 나눌 때 경계를 건널 자리를 보여 준다. 문서의 메시지에 해당하지 않는 기록은 넣지 않는다.
 */
public record Crossing(String from, String to, String name) {
    /** 기록의 종류마다 그때 경계를 건너는 메시지. 건너는 순서 */
    public static final Map<String, List<Crossing>> OF = new HashMap<>();

    private static void atec(String type, String... names) {
        for (String n : names) OF.merge(type, List.of(new Crossing("ATEC", "ETRI", n)), Crossing::join);
    }

    private static void etri(String type, String... names) {
        for (String n : names) OF.merge(type, List.of(new Crossing("ETRI", "ATEC", n)), Crossing::join);
    }

    private static List<Crossing> join(List<Crossing> a, List<Crossing> b) {
        return java.util.stream.Stream.concat(a.stream(), b.stream()).toList();
    }

    static {
        // 접수와 배차
        atec("missionCreated", "미션 전달");
        etri("taskAssigned", "배차 결과 전달");
        etri("teamAssigned", "구간 전달", "배차 결과 전달");
        etri("switched", "배차 결과 전달");
        etri("noCandidate", "배차 결과 전달");
        atec("missionWithdrawn", "요청 취소");
        // 인계
        etri("authenticated", "인증 결과 전달");
        atec("authenticated", "개방 요청");
        atec("handoverConfirmed", "인계 확정 통보");
        atec("handoverMismatch", "인계 불일치 통보");
        etri("passengersBoarded", "승차 기록 전달");
        atec("passengersBoarded", "탑승 확정 통보");
        etri("passengersAlighted", "하차 기록 전달");
        atec("passengersAlighted", "하차 확정 통보");
        etri("robotBoarded", "탑승 결과 전달");
        etri("robotAlighted", "하차 결과 전달");
        etri("overCapacity", "탑승 현황 전달");
        // 대기와 변경
        atec("waitExtended", "대기 연장 통보");
        atec("noRecipient", "노쇼 · 대기 초과 확정 통보");
        atec("contactChanged", "미션 갱신 전달");
        etri("contactChanged", "갱신 완료 전달");
        atec("viaAdded", "미션 갱신 전달");
        etri("viaAdded", "갱신 완료 전달");
        etri("orderJoined", "합류 가능 · 도착 예정 전달");
        atec("orderJoined", "미션 갱신 전달");
        etri("hubChanged", "구간 전달");
        // 운행편
        etri("tripCompleted", "운행 사실 전달");
        atec("runAdded", "운행편 변경 전달");
        atec("runCancelled", "운행편 변경 전달");
        atec("vehicleReplaced", "운행편 변경 전달");
        etri("deadlineRisk", "지연 사실 전달");
        // 장애
        etri("agentFailure", "장애 사실 전달");
        atec("dispositionChosen", "미션 처분 요청");
        atec("passengerChose", "미션 처분 요청");
        etri("reassigned", "처분 결과 전달");
        etri("agentRecovered", "처분 결과 전달");
    }
}
