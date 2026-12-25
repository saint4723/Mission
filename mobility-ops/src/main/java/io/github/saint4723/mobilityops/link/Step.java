package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/**
 * 차량에 보내는 주문의 한 단계 (플랫폼 공통 메시지). 제조사 형식으로 바꾸는 일은 연동 모듈이 맡는다.
 *
 * @param home  true면 차량을 정한 뒤 그 차량의 거점 좌표로 채운다
 * @param trip  이 단계가 속한 회차 번호 (없으면 null)
 * @param with  함께 움직이는 상대 차량 (타거나 넘겨주는 단계에만)
 * @param contact 사람을 확인하고 문을 여닫는 단계이면 그 접점의 이름 (Mission.contacts). 확인이 필요 없으면 null
 */
public record Step(Type type, Double x, Double y, String label, String stopId, Double maxSpeedKph, Integer seconds, Instant until,
                   Integer trip, Mark mark, boolean home, String with, String contact) {
    /**
     * LOAD는 직원이 화물을 싣고 확인할 때까지, HANDOVER는 수령인이 인증하고 꺼낼 때까지 기다린다.
     * UNLOAD는 반송한 화물을 직원이 꺼내는 것이다. DROP은 중계거점의 현장요원이나 무인보관함에 넘기는 것이다.
     * GIVE와 RECEIVE는 두 차량이 직접 주고받는 것, BOARD와 ALIGHT는 로봇이 PBV에 타고 내리는 것,
     * WAIT_BOARDED와 WAIT_ALIGHTED는 그동안 PBV가 문을 열고 기다리는 것이다.
     * WAIT_PASSENGERS는 승객이 모두 탈 때까지 기다리는 것이다. 접점에서는 도착한 때와 until 가운데 늦은 때부터 seconds초가 지나면 플랫폼이 더 기다릴지 정한다.
     * WAIT_DEPART는 정류장에서 문을 닫고 플랫폼의 출발 명령(DEPART)을 기다리는 것이다. until은 시각표의 출발 시각이다.
     * LET_OFF는 승객이 모두 내릴 때까지 기다리는 것이다. contact가 있는 단계는 문을 여닫는 것까지 포함한다.
     */
    public enum Type {
        MOVE, OPEN_DOOR, DWELL, WAIT_UNTIL, WAIT_DEPART, CLOSE_DOOR, LOAD, HANDOVER, UNLOAD, DROP, GIVE, RECEIVE, BOARD, ALIGHT, WAIT_BOARDED, WAIT_ALIGHTED, WAIT_PASSENGERS, LET_OFF;

        /** 화물이나 화물을 실은 로봇이 옮겨지는 단계 */
        public boolean handlesCargo() {
            return switch (this) {
                case LOAD, HANDOVER, UNLOAD, DROP, GIVE, RECEIVE, BOARD, ALIGHT, WAIT_BOARDED, WAIT_ALIGHTED -> true;
                default -> false;
            };
        }
    }

    /** 이 단계가 끝나면 회차가 출발했거나(DEPART) 끝났다(TRIP_END)는 표시 */
    public enum Mark { DEPART, TRIP_END }

    public static Step move(double x, double y, String label, String stopId, Double maxSpeedKph, Integer trip) {
        return new Step(Type.MOVE, x, y, label, stopId, maxSpeedKph, null, null, trip, null, false, null, null);
    }

    public static Step home(Double maxSpeedKph) {
        return new Step(Type.MOVE, null, null, "거점", null, maxSpeedKph, null, null, null, null, true, null, null);
    }

    public static Step act(Type type, Integer seconds, Instant until, Integer trip) {
        return new Step(type, null, null, null, null, null, seconds, until, trip, null, false, null, null);
    }

    public Step withMark(Mark m) {
        return new Step(type, x, y, label, stopId, maxSpeedKph, seconds, until, trip, m, home, with, contact);
    }

    public Step at(double nx, double ny) {
        return new Step(type, nx, ny, label, stopId, maxSpeedKph, seconds, until, trip, mark, home, with, contact);
    }

    public Step with(String agentId) {
        return new Step(type, x, y, label, stopId, maxSpeedKph, seconds, until, trip, mark, home, agentId, contact);
    }

    public Step contact(String key) {
        return new Step(type, x, y, label, stopId, maxSpeedKph, seconds, until, trip, mark, home, with, key);
    }

    public Step seconds(int sec) {
        return new Step(type, x, y, label, stopId, maxSpeedKph, sec, until, trip, mark, home, with, contact);
    }

    public Step until(Instant t) {
        return new Step(type, x, y, label, stopId, maxSpeedKph, seconds, t, trip, mark, home, with, contact);
    }
}
