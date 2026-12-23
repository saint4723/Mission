package io.github.saint4723.mobilityops.mission;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.link.Step;

/**
 * 임무 템플릿을 태스크와 단계로 펼친다. replicas는 차량 자리마다 태스크를 복제하고, repeat는 회차를 자리에 순서대로 나눈다.
 * 지금은 PBV 노선, 배송로봇, 호출형 템플릿이 쓰는 액션만 지원한다. sync는 연계 단계에서 더한다.
 */
public final class TemplateExpander {
    /** 위치 입력에 이 값을 주면 차량마다 자기 거점으로 간다 */
    public static final String AGENT_HOME = "agent.home";
    private static final Set<String> ACTIONS = Set.of("navigate", "followRoute", "openDoor", "dwell", "closeDoor", "load", "unload");
    private static final Pattern EXPR = Pattern.compile("^\\$\\{([^}]+)}$");
    private static final Pattern INDEXED = Pattern.compile("^(\\w+)\\[(\\d+)]$");

    private final Map<String, Object> template;
    private final Map<String, Object> route;
    private final Double zoneMaxKph;
    private final Map<String, Object> root = new LinkedHashMap<>();

    private TemplateExpander(Map<String, Object> template, Map<String, Object> params, Map<String, Object> route, Double zoneMaxKph) {
        this.template = template;
        this.route = route;
        this.zoneMaxKph = zoneMaxKph;
        Map<String, Object> inputs = new LinkedHashMap<>();
        Docs.map(template, "inputs").forEach((k, v) -> {
            Object given = params.get(k);
            if (given == null && v instanceof Map<?, ?> spec) given = spec.get("default");
            boolean required = !(v instanceof Map<?, ?> spec) || !Boolean.FALSE.equals(spec.get("required"));
            if (given == null && required) throw new IllegalArgumentException("필수 파라미터 누락: " + k);
            inputs.put(k, given);
        });
        root.put("inputs", inputs);
        root.put("route", route);
    }

    /** 아직 실행할 수 없는 부분 */
    public static List<String> unsupported(Map<String, Object> tpl) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> t : Docs.maps(tpl, "tasks")) {
            if (t.containsKey("sync")) out.add("태스크 " + t.get("id") + ": sync는 아직 지원하지 않음");
            for (Map<String, Object> a : Docs.maps(t, "actions")) {
                String name = String.valueOf(a.get("action"));
                if (!ACTIONS.contains(name)) out.add("태스크 " + t.get("id") + ": 액션 " + name + "은 아직 지원하지 않음");
                String none = Docs.str(a, "params", "onNoRecipient");
                if (none != null && !"returnToPickup".equals(none)) out.add("태스크 " + t.get("id") + ": onNoRecipient " + none + "은 아직 지원하지 않음");
            }
        }
        return out;
    }

    /** mission에 회차와 태스크, 예외 규칙을 채운다. */
    public static void expand(Mission mission, Map<String, Object> template, Map<String, Object> params, Map<String, Object> route, Double zoneMaxKph) {
        new TemplateExpander(template, params, route, zoneMaxKph).run(mission);
    }

    private void run(Mission m) {
        int slots = template.containsKey("replicas") ? intOf(eval(Docs.get(template, "replicas", "count"))) : 1;
        for (Map<String, Object> t : Docs.maps(template, "tasks")) {
            if (!t.containsKey("repeat")) continue;
            int count = intOf(eval(Docs.get(t, "repeat", "count")));
            Instant start = instant(eval(Docs.get(t, "repeat", "schedule", "start")));
            double interval = ((Number) eval(Docs.get(t, "repeat", "schedule", "intervalMin"))).doubleValue();
            for (int i = 0; i < count; i++) {
                Mission.Trip trip = new Mission.Trip();
                trip.index = i;
                trip.slot = i % slots;
                trip.departure = start.plusSeconds(Math.round(interval * 60 * i));
                m.trips.add(trip);
            }
        }
        for (int s = 0; s < slots; s++) for (Map<String, Object> t : Docs.maps(template, "tasks")) m.tasks.add(task(m, t, s));
        Object tol = Docs.get(template, "sla", "onTimeToleranceSec");
        m.toleranceSec = tol instanceof Number n ? n.intValue() : 180;
        Map<String, List<Map<String, Object>>> rules = new LinkedHashMap<>();
        Docs.map(template, "exceptions").keySet().forEach(k -> rules.put(k, Docs.maps(template, "exceptions", k)));
        m.exceptions = rules;
    }

    private Mission.Task task(Mission m, Map<String, Object> t, int slot) {
        Mission.Task out = new Mission.Task();
        out.templateTask = Docs.str(t, "id");
        out.id = out.templateTask + "-" + (slot + 1);
        out.title = Docs.str(t, "title");
        out.slot = slot;
        if (t.get("after") instanceof List<?> l) l.forEach(a -> out.after.add(a + "-" + (slot + 1)));
        String same = Docs.str(t, "assign", "sameAgentAs");
        out.sameAgentAs = same == null ? null : same + "-" + (slot + 1);
        if (t.get("requires") instanceof List<?> l) l.forEach(c -> out.requires.add(String.valueOf(c)));
        Map<String, Object> c = Docs.map(t, "constraints");
        out.zone = c.containsKey("odd") ? String.valueOf(eval(c.get("odd"))) : null;
        out.minBatteryPct = c.containsKey("minBatteryPct") ? intOf(eval(c.get("minBatteryPct"))) : null;
        out.minPassengerCapacity = c.containsKey("minPassengerCapacity") ? intOf(eval(c.get("minPassengerCapacity"))) : null;
        out.maxWeightKg = c.containsKey("maxWeightKg") ? Docs.num(eval(c.get("maxWeightKg"))) : null;
        out.parcelSize = c.containsKey("parcelSize") ? String.valueOf(eval(c.get("parcelSize"))) : null;
        List<Integer> trips = t.containsKey("repeat") ? m.trips.stream().filter(x -> x.slot == slot).map(x -> x.index).toList() : List.of();
        for (Map<String, Object> a : Docs.maps(t, "actions")) {
            if (trips.isEmpty()) {
                out.steps.addAll(action(a, null, null));
            } else {
                for (int i : trips) out.steps.addAll(action(a, m.trip(i), null));
            }
        }
        return out;
    }

    private List<Step> action(Map<String, Object> a, Mission.Trip trip, Map<String, Object> stop) {
        Integer no = trip == null ? null : trip.index;
        return switch (String.valueOf(a.get("action"))) {
            case "navigate" -> {
                Object to = eval(Docs.get(a, "params", "to"));
                if (AGENT_HOME.equals(to)) yield List.of(Step.home(zoneMaxKph));
                Map<String, Object> dest = asMap(to);
                // 정류장이면 그 안의 location, 아니면 위치 값 자체
                Map<String, Object> loc = dest.containsKey("location") ? Docs.map(dest, "location") : dest;
                yield List.of(Step.move(Docs.num(loc.get("x")), Docs.num(loc.get("y")), dest.containsKey("name") ? Docs.str(dest, "name") : "거점", null, zoneMaxKph, no));
            }
            case "openDoor" -> List.of(Step.act(Step.Type.OPEN_DOOR, null, null, no));
            case "closeDoor" -> List.of(Step.act(Step.Type.CLOSE_DOOR, null, null, no));
            case "dwell" -> {
                Object sec = Docs.get(a, "params", "seconds");
                Object v = "${stop.dwellSec}".equals(sec) && stop != null
                        ? stop.getOrDefault("dwellSec", route.getOrDefault("defaultDwellSec", 30)) : eval(sec);
                yield List.of(Step.act(Step.Type.DWELL, intOf(v), null, no));
            }
            case "load" -> List.of(Step.act(Step.Type.LOAD, null, null, no));
            case "unload" -> List.of(Step.act(Step.Type.HANDOVER, intOf(eval(Docs.get(a, "params", "waitMin"))) * 60, null, no));
            case "followRoute" -> trip(a, trip);
            default -> throw new IllegalArgumentException("지원하지 않는 액션: " + a.get("action"));
        };
    }

    /** 노선 한 회차. round-trip은 종점에서 돌아와 기점에서, loop는 첫 정류장으로 돌아와 끝난다. one-way는 빈 차로 기점에 돌아온다. */
    private List<Step> trip(Map<String, Object> a, Mission.Trip trip) {
        List<Map<String, Object>> stops = Docs.maps(route, "stops");
        String shape = route.containsKey("shape") ? Docs.str(route, "shape") : "one-way";
        List<Map<String, Object>> atStop = Docs.maps(a, "params", "atEachStop");
        List<Step> out = new ArrayList<>();
        visit(out, stops.getFirst(), atStop, trip, true);
        for (int i = 1; i < stops.size(); i++) {
            via(out, Docs.maps(stops.get(i - 1), "via"), trip);
            visit(out, stops.get(i), atStop, trip, false);
        }
        switch (shape) {
            case "round-trip" -> {
                if (route.containsKey("returnStops")) {
                    List<Map<String, Object>> back = Docs.maps(route, "returnStops");
                    for (int i = 0; i < back.size(); i++) {
                        if (i > 0) via(out, Docs.maps(back.get(i - 1), "via"), trip);
                        visit(out, back.get(i), atStop, trip, false);
                    }
                } else {
                    for (int i = stops.size() - 2; i >= 0; i--) {
                        via(out, Docs.maps(stops.get(i), "via").reversed(), trip);
                        visit(out, stops.get(i), atStop, trip, false);
                    }
                }
            }
            case "loop" -> {
                via(out, Docs.maps(stops.getLast(), "via"), trip);
                visit(out, stops.getFirst(), atStop, trip, false);
            }
            default -> via(out, List.of(Docs.map(stops.getFirst(), "location")), trip);
        }
        out.set(out.size() - 1, out.getLast().withMark(Step.Mark.TRIP_END));
        return out;
    }

    private void via(List<Step> out, List<Map<String, Object>> points, Mission.Trip trip) {
        for (Map<String, Object> p : points) out.add(Step.move(Docs.num(p.get("x")), Docs.num(p.get("y")), "경유 지점", null, zoneMaxKph, trip.index));
    }

    private void visit(List<Step> out, Map<String, Object> stop, List<Map<String, Object>> atStop, Mission.Trip trip, boolean first) {
        Map<String, Object> loc = Docs.map(stop, "location");
        out.add(Step.move(Docs.num(loc.get("x")), Docs.num(loc.get("y")), Docs.str(stop, "name"), Docs.str(stop, "id"), zoneMaxKph, trip.index));
        List<Step> acts = new ArrayList<>();
        for (Map<String, Object> a : atStop) acts.addAll(action(a, trip, stop));
        if (first) {
            // 출발 시각까지 문을 열고 기다린 뒤 떠난다
            int close = acts.size();
            while (close > 0 && acts.get(close - 1).type() == Step.Type.CLOSE_DOOR) close--;
            acts.add(close, Step.act(Step.Type.WAIT_UNTIL, null, trip.departure, trip.index));
            acts.set(acts.size() - 1, acts.getLast().withMark(Step.Mark.DEPART));
        }
        out.addAll(acts);
    }

    /** "${inputs.depot}", "${route.stops[0]}" 같은 참조식의 값. 참조식이 아니면 그대로. */
    private Object eval(Object v) {
        if (!(v instanceof String s)) return v;
        Matcher m = EXPR.matcher(s);
        if (!m.matches()) return v;
        Object cur = root;
        for (String part : m.group(1).split("\\.")) {
            Matcher ix = INDEXED.matcher(part);
            boolean indexed = ix.matches();
            cur = asMap(cur).get(indexed ? ix.group(1) : part);
            if (indexed && cur instanceof List<?> l) cur = l.get(Integer.parseInt(ix.group(2)));
        }
        if (cur == null) throw new IllegalArgumentException("참조식의 값이 없음: " + s);
        return cur;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new IllegalArgumentException("맵이 아닌 값: " + o);
    }

    private static int intOf(Object v) {
        return ((Number) v).intValue();
    }

    private static Instant instant(Object v) {
        return v instanceof Instant i ? i : OffsetDateTime.parse(String.valueOf(v)).toInstant();
    }
}
