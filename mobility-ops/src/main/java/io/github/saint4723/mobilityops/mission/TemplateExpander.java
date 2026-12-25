package io.github.saint4723.mobilityops.mission;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.link.Step;

/**
 * 임무 템플릿을 태스크와 단계로 펼친다. replicas는 차량 자리마다 태스크를 복제하고, repeat는 회차를 자리에 순서대로 나눈다.
 * sameAgentAs가 없는 태스크마다 차량 자리를 따로 두므로 연계 임무에는 차량이 여러 대 들어간다.
 */
public final class TemplateExpander {
    /** 위치 입력에 이 값을 주면 차량마다 자기 거점으로 간다 */
    public static final String AGENT_HOME = "agent.home";
    private static final Set<String> ACTIONS = Set.of("navigate", "followRoute", "openDoor", "dwell", "closeDoor", "load", "unload",
            "handover", "board", "alight", "waitFor");
    private static final Pattern EXPR = Pattern.compile("^\\$\\{([^}]+)}$");
    private static final Pattern INDEXED = Pattern.compile("^(\\w+)\\[(\\d+)]$");

    private final Map<String, Object> template;
    private final Map<String, Object> route;
    private final Map<String, Double> zoneKph;
    private Double zoneMaxKph; // 지금 펼치는 태스크의 구역 제한 속도
    private final Map<String, Object> root = new LinkedHashMap<>();
    private final Map<Integer, Map<String, Object>> at = new LinkedHashMap<>(); // 차량 자리마다 마지막으로 간 곳
    private final Set<String> storage = new HashSet<>(); // 보관할 수 있는 거점에서 하는 태스크
    private final Set<Integer> onRoad = new HashSet<>(); // PBV가 맡는 차량 자리
    private Map<String, Object> meeting, meetingAt; // 지금 펼치는 태스크가 상대와 만나는 거점과 그 위치

    private TemplateExpander(Map<String, Object> template, Map<String, Object> params, Map<String, Object> route, Double zoneMaxKph, Map<String, Double> zoneKph) {
        this.template = template;
        this.route = route;
        this.zoneMaxKph = zoneMaxKph;
        this.zoneKph = zoneKph;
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
        root.put("agent", Map.of("home", AGENT_HOME)); // ${agent.home}: 차량을 정한 뒤에 채운다
    }

    /** 아직 실행할 수 없는 부분 */
    public static List<String> unsupported(Map<String, Object> tpl) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> t : Docs.maps(tpl, "tasks")) {
            for (Map<String, Object> a : Docs.maps(t, "actions")) {
                String name = String.valueOf(a.get("action"));
                if (!ACTIONS.contains(name)) out.add("태스크 " + t.get("id") + ": 액션 " + name + "은 아직 지원하지 않음");
                String none = Docs.str(a, "params", "onNoRecipient");
                if (none != null && !none.equals("returnToPickup") && !none.equals("returnToBase")) out.add("태스크 " + t.get("id") + ": onNoRecipient " + none + "은 아직 지원하지 않음");
            }
        }
        return out;
    }

    /** mission에 회차와 태스크, 예외 규칙을 채운다. */
    public static void expand(Mission mission, Map<String, Object> template, Map<String, Object> params, Map<String, Object> route, Double zoneMaxKph) {
        new TemplateExpander(template, params, route, zoneMaxKph, null).run(mission);
    }

    /** 차량마다 다니는 구역이 다른 임무. 태스크의 구역에 맞는 제한 속도를 쓴다. */
    public static void expand(Mission mission, Map<String, Object> template, Map<String, Object> params, Map<String, Double> zoneKph) {
        new TemplateExpander(template, params, null, null, zoneKph).run(mission);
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
        List<String> roots = Docs.maps(template, "tasks").stream().filter(t -> Docs.str(t, "assign", "sameAgentAs") == null).map(t -> Docs.str(t, "id")).toList();
        for (int s = 0; s < slots; s++) for (Map<String, Object> t : Docs.maps(template, "tasks")) m.tasks.add(task(m, t, s, roots));
        meetWithoutStorage(m);
        contacts(m);
        Object tol = Docs.get(template, "sla", "onTimeToleranceSec");
        m.toleranceSec = tol instanceof Number n ? n.intValue() : 180;
        Map<String, List<Map<String, Object>>> rules = new LinkedHashMap<>();
        Docs.map(template, "exceptions").keySet().forEach(k -> rules.put(k, Docs.maps(template, "exceptions", k)));
        m.exceptions = rules;
    }

    /** 접점의 이름. 배송은 PICKUP, DESTINATION, RETURN과 중계거점의 일마다 하나, 호출은 BOARDING, ALIGHTING */
    public static final String PICKUP = "pickup", DESTINATION = "destination", RETURN = "return", BOARDING = "boarding", ALIGHTING = "alighting", TRANSFER = "transfer", VIA = "via-", JOIN = "pickup-";

    /** 사람이 화물을 넘기거나 타고 내리는 단계마다 접점을 정한다. 문을 여닫는 것은 접점에 들어간다. */
    private void contacts(Mission m) {
        for (Mission.Task t : m.tasks) {
            if (m.call != null) {
                List<Step> merged = new ArrayList<>();
                for (Step s : t.steps) {
                    if (s.type() == Step.Type.WAIT_PASSENGERS) merged.add(s.contact(BOARDING));
                    else if (s.type() == Step.Type.DWELL) merged.add(Step.act(Step.Type.LET_OFF, s.seconds(), null, s.trip()).contact(ALIGHTING));
                    else if (s.type() != Step.Type.OPEN_DOOR && s.type() != Step.Type.CLOSE_DOOR) merged.add(s);
                }
                t.steps = merged;
                m.contacts.computeIfAbsent(BOARDING, k -> Mission.Contact.of("승객", false, "pin"));
                m.contacts.computeIfAbsent(ALIGHTING, k -> Mission.Contact.of("승객", false, "pin"));
            }
            if (m.delivery == null) continue;
            for (int i = 0; i < t.steps.size(); i++) {
                String key = switch (t.steps.get(i).type()) {
                    case LOAD -> m.contacts.containsKey(PICKUP) ? t.staffHours.isEmpty() ? null : "hub-" + t.id : PICKUP; // 무인보관함은 사람을 확인하지 않는다
                    case DROP -> t.staffHours.isEmpty() ? Lockers.FROM_ROBOT : "hub-" + t.id;
                    case HANDOVER -> DESTINATION;
                    default -> null;
                };
                if (key == null) continue;
                m.contacts.put(key, key.equals(Lockers.FROM_ROBOT) ? Mission.Contact.device() : key.equals(PICKUP) ? m.delivery.order != null ? Mission.Contact.of(m.delivery.order.name, true, "pin") : Mission.Contact.of("보내는 분", false, "pin") : key.equals(DESTINATION) ? Mission.Contact.of("받는 분", false, m.delivery.handoverMethod)
                        : Mission.Contact.of("현장요원", true, "pin"));
                t.steps.set(i, t.steps.get(i).contact(key));
            }
        }
    }

    /** 보관할 수 없는 거점에서는 받아 갈 차량이 와 있어야 현장요원에게 넘긴다. */
    private void meetWithoutStorage(Mission m) {
        for (Mission.Task load : m.tasks) {
            if (at.get(load.slot) == null || load.staffHours.isEmpty() || load.steps.stream().noneMatch(s -> s.type() == Step.Type.LOAD) || storage.contains(load.id)) continue;
            List<Mission.Task> before = load.after.stream().map(m::task).toList();
            before.stream().filter(d -> d.slot != load.slot && !d.staffHours.isEmpty() && d.steps.stream().anyMatch(s -> s.type() == Step.Type.DROP))
                    .forEach(d -> before.stream().filter(a -> a.slot == load.slot).forEach(a -> d.after.add(a.id)));
        }
    }

    private static int root(Map<String, Object> template, Map<String, Object> t, List<String> roots) {
        String same = Docs.str(t, "assign", "sameAgentAs");
        if (same == null) return roots.indexOf(Docs.str(t, "id"));
        return root(template, Docs.maps(template, "tasks").stream().filter(o -> same.equals(o.get("id"))).findFirst().orElseThrow(), roots);
    }

    private Mission.Task task(Mission m, Map<String, Object> t, int slot, List<String> roots) {
        Mission.Task out = new Mission.Task();
        out.templateTask = Docs.str(t, "id");
        out.id = out.templateTask + "-" + (slot + 1);
        out.title = Docs.str(t, "title");
        out.slot = slot * roots.size() + root(template, t, roots);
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
        if (zoneKph != null && out.zone != null) zoneMaxKph = zoneKph.get(out.zone);
        sync(out, t, slot);
        List<Integer> trips = t.containsKey("repeat") ? m.trips.stream().filter(x -> x.slot == slot).map(x -> x.index).toList() : List.of();
        for (Map<String, Object> a : Docs.maps(t, "actions")) {
            relay(m, out, a);
            if (trips.isEmpty()) {
                out.steps.addAll(action(a, null, null));
            } else {
                for (int i : trips) out.steps.addAll(action(a, m.trip(i), null));
            }
        }
        if (out.requires.contains("navigate.road")) onRoad.add(out.slot);
        if (m.relay != null && out.steps.stream().noneMatch(Step::home)) {
            Object hub = meeting != null ? meeting.get("id") : at.getOrDefault(out.slot, Map.of()).get("id");
            if (m.relay.hubs.stream().anyMatch(h -> h.id().equals(hub))) out.hub = String.valueOf(hub);
        }
        if (m.relay != null && onRoad.contains(out.slot) && out.steps.stream().noneMatch(Step::home)) {
            out.bay = out.hub;
        }
        return out;
    }

    private void sync(Mission.Task out, Map<String, Object> t, int slot) {
        meeting = meetingAt = null;
        if (!t.containsKey("sync")) return;
        ConfigSnapshot.strings(Docs.get(t, "sync", "with")).forEach(w -> out.syncWith.add(w + "-" + (slot + 1)));
        Object wait = Docs.get(t, "sync", "waitMin");
        out.waitMin = wait == null ? null : intOf(eval(wait));
        meeting = asMap(eval(Docs.get(t, "sync", "at")));
        meetingAt = Docs.map(meeting, "location");
    }

    /** 액션에서 단계로 남지 않는 것: 떠날 시각을 맞출 상대, 현장요원의 근무 시간, 수령인이 없을 때 갈 곳 */
    private void relay(Mission m, Mission.Task out, Map<String, Object> a) {
        Map<String, Object> p = Docs.map(a, "params");
        switch (String.valueOf(a.get("action"))) {
            case "navigate" -> {
                if (p.containsKey("arriveWith")) out.arriveWith = p.get("arriveWith") + "-1";
                if (eval(p.get("to")) instanceof Map<?, ?>) at.put(out.slot, asMap(eval(p.get("to"))));
            }
            case "load", "unload" -> {
                Map<String, Object> hub = at.getOrDefault(out.slot, Map.of());
                if ("staff".equals(p.get("confirmBy")) || "staff".equals(p.get("to"))) out.staffHours.addAll(ConfigSnapshot.strings(hub.get("staffHours")));
                if (Boolean.TRUE.equals(hub.get("storage"))) storage.add(out.id);
                if ("returnToBase".equals(p.get("onNoRecipient")) && m.delivery != null) m.delivery.returnToBase = true;
            }
            default -> {}
        }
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
            case "load" -> List.of(Step.act(Step.Type.LOAD, waitSec(a), null, no));
            case "handover" -> List.of(Step.act("give".equals(Docs.str(a, "params", "role")) ? Step.Type.GIVE : Step.Type.RECEIVE, null, null, no));
            case "board" -> List.of(Step.act(Step.Type.BOARD, null, null, no));
            case "alight" -> List.of(Step.act(Step.Type.ALIGHT, null, null, no).at(Docs.num(meetingAt.get("x")), Docs.num(meetingAt.get("y"))));
            case "waitFor" -> "passengersBoarded".equals(Docs.str(a, "params", "event")) ? List.of(Step.act(Step.Type.WAIT_PASSENGERS, intOf(eval(Docs.get(a, "params", "timeoutMin"))) * 60, null, no)) : List.of(Step.act(switch (String.valueOf(Docs.str(a, "params", "event"))) {
                case "robotBoarded" -> Step.Type.WAIT_BOARDED;
                case "robotAlighted" -> Step.Type.WAIT_ALIGHTED;
                default -> throw new IllegalArgumentException("지원하지 않는 waitFor: " + Docs.str(a, "params", "event"));
            }, null, null, no));
            // 넘길 곳(to)이 있으면 현장요원이나 보관함에, 없으면 수령인에게 건넨다
            case "unload" -> Docs.get(a, "params", "to") != null ? List.of(Step.act(Step.Type.DROP, waitSec(a), null, no))
                    : List.of(Step.act(Step.Type.HANDOVER, intOf(eval(Docs.get(a, "params", "waitMin"))) * 60, null, no));
            case "followRoute" -> trip(a, trip);
            default -> throw new IllegalArgumentException("지원하지 않는 액션: " + a.get("action"));
        };
    }

    /** 사람을 기다리는 시간(초). 정하지 않았으면 null */
    private Integer waitSec(Map<String, Object> a) {
        Object min = Docs.get(a, "params", "timeoutMin");
        return min == null ? null : intOf(eval(min)) * 60;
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
        // 마지막 정류장에서는 더 태우지 않으므로 출발 시각이 없다
        int last = out.size() - 1;
        while (out.get(last).stopId() == null) last--;
        for (int i = out.size() - 1; i > last; i--) if (out.get(i).type() == Step.Type.WAIT_UNTIL || out.get(i).type() == Step.Type.WAIT_DEPART) out.remove(i);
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
        // 출발 시각이 다 될 때까지 문을 열어 두고, 닫은 뒤 플랫폼의 명령으로 떠난다. 정류장마다의 시각은 RouteMissionPlanner가 채운다
        int close = acts.size();
        while (close > 0 && acts.get(close - 1).type() == Step.Type.CLOSE_DOOR) close--;
        acts.add(close, Step.act(Step.Type.WAIT_UNTIL, null, trip.departure, trip.index));
        Step go = Step.act(Step.Type.WAIT_DEPART, null, trip.departure, trip.index);
        acts.add(first ? go.withMark(Step.Mark.DEPART) : go);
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
