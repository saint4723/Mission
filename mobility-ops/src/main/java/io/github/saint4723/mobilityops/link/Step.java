package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/**
 * 차량에 보내는 주문의 한 단계 (플랫폼 공통 메시지). 제조사 형식으로 바꾸는 일은 연동 모듈이 맡는다.
 *
 * @param home  true면 차량을 정한 뒤 그 차량의 거점 좌표로 채운다
 * @param trip  이 단계가 속한 회차 번호 (없으면 null)
 */
public record Step(Type type, Double x, Double y, String label, String stopId, Double maxSpeedKph, Integer seconds, Instant until,
                   Integer trip, Mark mark, boolean home) {
    /**
     * LOAD는 직원이 화물을 싣고 확인할 때까지, HANDOVER는 수령인이 인증하고 꺼낼 때까지(최대 seconds초) 기다린다.
     * UNLOAD는 반송한 화물을 직원이 꺼내는 것이다.
     */
    public enum Type { MOVE, OPEN_DOOR, DWELL, WAIT_UNTIL, CLOSE_DOOR, LOAD, HANDOVER, UNLOAD }

    /** 이 단계가 끝나면 회차가 출발했거나(DEPART) 끝났다(TRIP_END)는 표시 */
    public enum Mark { DEPART, TRIP_END }

    public static Step move(double x, double y, String label, String stopId, Double maxSpeedKph, Integer trip) {
        return new Step(Type.MOVE, x, y, label, stopId, maxSpeedKph, null, null, trip, null, false);
    }

    public static Step home(Double maxSpeedKph) {
        return new Step(Type.MOVE, null, null, "거점", null, maxSpeedKph, null, null, null, null, true);
    }

    public static Step act(Type type, Integer seconds, Instant until, Integer trip) {
        return new Step(type, null, null, null, null, null, seconds, until, trip, null, false);
    }

    public Step withMark(Mark m) {
        return new Step(type, x, y, label, stopId, maxSpeedKph, seconds, until, trip, m, home);
    }

    public Step at(double nx, double ny) {
        return new Step(type, nx, ny, label, stopId, maxSpeedKph, seconds, until, trip, mark, home);
    }
}
