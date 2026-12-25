package io.github.saint4723.mobilityops.config;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.road.RoadNetwork;

/** 한 번에 읽어 검증을 마친 설정 묶음. 문서는 id로 찾는다. roads는 길망 파일이 없으면 null */
public record ConfigSnapshot(Path source, Instant loadedAt, Map<String, Map<String, Object>> routes, Map<String, Map<String, Object>> zones,
                             Map<String, Map<String, Object>> sites, Map<String, Agent> agents, Map<String, Map<String, Object>> services,
                             Map<String, Map<String, Object>> assignments, Map<String, Map<String, Object>> templates, Map<String, Map<String, Object>> relayHubs,
                             Map<String, Map<String, Object>> lockers, Map<String, Map<String, Object>> infra, RoadNetwork roads, List<String> notices) {
    /** 지도 좌표의 원점 */
    public static final GeoFrame FRAME = new GeoFrame("demo-map", 36.4801, 127.289);

    /** 이 환적 방식의 연계 배송 템플릿. 없으면 null */
    public Map<String, Object> relayTemplate(String method) {
        return templates.values().stream().filter(t -> method.equals(Docs.str(t, "metadata", "transferMethod"))).findFirst().orElse(null);
    }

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

    /** at에 서비스가 운영하지 않으면 그 이유, 운영하면 null */
    public static String closed(Map<String, Object> service, ZonedDateTime at) {
        int minute = at.toLocalTime().toSecondOfDay() / 60;
        List<Map<String, Object>> today = Docs.maps(service, "hours").stream().filter(h -> strings(h.get("days")).contains(day(at.toLocalDate()))).toList();
        if (today.isEmpty()) return "운영하지 않는 요일입니다";
        if (today.stream().anyMatch(h -> minute >= minutes(h.get("from")) && minute < minutes(h.get("to")))) return null;
        return "운영 시간이 아닙니다 (그날 " + String.join(", ", today.stream().map(h -> h.get("from") + "~" + h.get("to")).toList()) + ")";
    }

    /** "08:00-20:00" 같은 시간대 가운데 at이 드는 것이 있는지. 시간대가 없으면 늘 열려 있는 것이다 */
    public static boolean within(List<String> hours, Instant at) {
        int minute = at.atZone(RouteMissionPlanner.KST).toLocalTime().toSecondOfDay() / 60;
        return hours.isEmpty() || hours.stream().map(h -> h.split("-")).anyMatch(h -> minute >= minutes(h[0]) && minute < minutes(h[1]));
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
