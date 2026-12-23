package io.github.saint4723.mobilityops.fleet;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 차량 ODD가 서비스 ODD를 덮는지 (tools/service_rules.py의 odd_gaps와 같은 규칙). */
public final class OddMatch {
    private static final Map<String, String> LABEL = Map.of("day", "주간", "night", "야간", "clear", "맑음", "rain", "비", "snow", "눈", "fog", "안개");

    private OddMatch() {}

    public static List<String> gaps(Agent a, Agent.Odd need) {
        if (need == null) return List.of();
        if (a.odd() == null) return List.of("차량 ODD가 없음");
        List<String> out = new ArrayList<>();
        miss(need.zones(), a.odd().zones()).forEach(z -> out.add("구역 " + z + " 운행 불가"));
        if (!a.odd().timeOfDay().isEmpty()) miss(need.timeOfDay(), a.odd().timeOfDay()).forEach(t -> out.add(LABEL.getOrDefault(t, t) + " 운행 불가"));
        if (!a.odd().weather().isEmpty()) miss(need.weather(), a.odd().weather()).forEach(w -> out.add(LABEL.getOrDefault(w, w) + " 운행 불가"));
        return out;
    }

    private static List<String> miss(List<String> need, List<String> have) {
        return need.stream().filter(v -> !have.contains(v)).toList();
    }
}
