package io.github.saint4723.mobilityops.config;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.fleet.Agent;

/** 한 번에 읽어 검증을 마친 설정 묶음. 문서는 id로 찾는다. */
public record ConfigSnapshot(Path source, Instant loadedAt, Map<String, Map<String, Object>> routes, Map<String, Map<String, Object>> zones,
                             Map<String, Map<String, Object>> sites, Map<String, Agent> agents, Map<String, Map<String, Object>> services,
                             Map<String, Map<String, Object>> assignments, Map<String, Map<String, Object>> templates, List<String> notices) {

    /** date의 time에 이 서비스에 배정된 차량 */
    public List<String> assignedAgents(String serviceId, LocalDate date, LocalTime time) {
        Set<String> out = new LinkedHashSet<>();
        for (Map<String, Object> e : activeEntries(date, time)) {
            if (serviceId.equals(Docs.str(e, "service", "ref"))) out.addAll(strings(e.get("agents")));
        }
        return List.copyOf(out);
    }

    /** date의 time에 serviceId가 아닌 다른 서비스에 배정된 차량 */
    public Set<String> assignedElsewhere(String serviceId, LocalDate date, LocalTime time) {
        Set<String> out = new LinkedHashSet<>();
        for (Map<String, Object> e : activeEntries(date, time)) {
            if (!serviceId.equals(Docs.str(e, "service", "ref"))) out.addAll(strings(e.get("agents")));
        }
        return out;
    }

    private List<Map<String, Object>> activeEntries(LocalDate date, LocalTime time) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : assignments.values()) {
            if (date.isBefore(LocalDate.parse(Docs.str(a, "validFrom"))) || date.isAfter(LocalDate.parse(Docs.str(a, "validTo")))) continue;
            for (Map<String, Object> e : Docs.maps(a, "entries")) {
                if (e.containsKey("days") && !strings(e.get("days")).contains(day(date))) continue;
                int t = time.toSecondOfDay() / 60;
                if (e.containsKey("from") && (t < minutes(e.get("from")) || t >= minutes(e.get("to")))) continue;
                out.add(e);
            }
        }
        return out;
    }

    /** mon, tue, ... */
    public static String day(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toLowerCase(Locale.ROOT);
    }

    /** "24:00"도 받는다 */
    public static int minutes(Object hhmm) {
        String[] p = String.valueOf(hhmm).split(":");
        return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
    }

    public static List<String> strings(Object v) {
        return v instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }

    public static Agent.Odd odd(Map<String, Object> m) {
        if (m == null || m.isEmpty()) return null;
        return new Agent.Odd(strings(m.get("zones")), strings(m.get("timeOfDay")), strings(m.get("weather")), Docs.num(m.get("maxSpeedKph")));
    }
}
