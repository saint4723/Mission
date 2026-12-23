package io.github.saint4723.mission.core;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * PBV 정기 노선 주문의 운행표 미리보기. 템플릿 pbv-fixed-route의 규칙대로
 * 회차 i는 첫 출발 + i × 배차 간격에 출발하고, 회차는 차량에 순서대로(i mod 차량 수) 나눈다.
 */
public final class Timetable {
    public record Trip(int index, int vehicle, OffsetDateTime departure) {}

    private Timetable() {}

    public static List<Trip> of(Map<String, Object> params) {
        List<Trip> out = new ArrayList<>();
        Object first = params.get("firstDepartureTime");
        if (!(params.get("tripCount") instanceof Integer trips) || !(params.get("vehicleCount") instanceof Integer vehicles)
                || !(params.get("headwayMin") instanceof Number headway) || !(first instanceof String s) || !DocChecker.isDateTime(s)
                || trips < 1 || vehicles < 1 || trips > 1000) {
            return out;
        }
        OffsetDateTime t0 = OffsetDateTime.parse(s);
        long stepSec = Math.round(headway.doubleValue() * 60);
        for (int i = 0; i < trips; i++) out.add(new Trip(i + 1, i % vehicles + 1, t0.plusSeconds(stepSec * i)));
        return out;
    }
}
