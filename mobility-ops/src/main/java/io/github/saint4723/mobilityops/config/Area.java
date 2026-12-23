package io.github.saint4723.mobilityops.config;

import java.util.List;
import java.util.Map;

import io.github.saint4723.mission.core.Docs;

/** 꼭짓점으로 적은 다각형 구역 */
public final class Area {
    private Area() {}

    public static boolean contains(List<Map<String, Object>> polygon, double x, double y) {
        boolean in = false;
        for (int i = 0, j = polygon.size() - 1; i < polygon.size(); j = i++) {
            double xi = Docs.num(polygon.get(i).get("x")), yi = Docs.num(polygon.get(i).get("y"));
            double xj = Docs.num(polygon.get(j).get("x")), yj = Docs.num(polygon.get(j).get("y"));
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }
}
