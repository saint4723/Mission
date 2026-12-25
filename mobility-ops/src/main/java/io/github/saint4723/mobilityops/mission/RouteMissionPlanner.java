package io.github.saint4723.mobilityops.mission;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;

/** PBV 노선 서비스의 시간표와 배정표로 그날의 운행 임무를 만든다. */
@Component
public class RouteMissionPlanner {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** 정류장의 출발 시각보다 이만큼 먼저 문을 닫기 시작한다 */
    private static final int CLOSE_SEC = 10;
    /** 서비스가 최소 배터리를 정하지 않았을 때 쓴다 */
    private static final int MIN_BATTERY_PCT = 40;

    /**
     * 운행편이 한 정류장에 서는 것
     *
     * @param no     운행편 안의 순서. 왕복 노선은 같은 정류장에 두 번 설 수 있다
     * @param depart 시각표의 출발 시각. 마지막 정류장이면 null
     */
    public record Visit(int no, String stopId, String name, Instant arrive, Instant depart) {}

    /**
     * 시각표의 운행편 하나
     *
     * @param key      운행편 식별자
     * @param capacity 판매 기준 정원
     */
    public record Run(String key, String serviceId, Instant departure, int capacity, List<String> agents, List<Visit> visits) {}

    /** 첫 정류장을 떠난 뒤 정류장마다 도착하고 떠나는 때(초). depart가 -1이면 떠나지 않는다 */
    private record Offset(String stopId, String name, long arrive, long depart) {}

    private final Travel travel;
    private ConfigSnapshot offsetsOf;
    private final Map<String, List<Offset>> offsets = new HashMap<>();

    public RouteMissionPlanner(Travel travel) {
        this.travel = travel;
    }

    /** date에 after 이후 출발하는 회차의 임무. 배정된 차량이 달라지는 시각에서 임무를 나눈다. */
    public List<Mission> plan(ConfigSnapshot cfg, LocalDate date, Instant after, int run) {
        List<Mission> out = new ArrayList<>();
        cfg.services().keySet().forEach(id -> groups(cfg, id, date, after, (times, agents, headway) -> out.add(mission(cfg, id, times, agents, headway, run))));
        return out;
    }

    /** date의 시각표. 배정된 차량이 없는 시각의 운행편은 없다. */
    public List<Run> timetable(ConfigSnapshot cfg, String id, LocalDate date) {
        List<Run> out = new ArrayList<>();
        groups(cfg, id, date, Instant.EPOCH, (times, agents, headway) -> {
            int capacity = capacity(cfg, id, agents);
            for (Instant dep : times) out.add(new Run(key(id, dep), id, dep, capacity, agents, visits(offsets(cfg, id, slowest(cfg, agents)), dep)));
        });
        return out;
    }

    /** 판매 기준 정원: 서비스가 정한 최소 정원. 정하지 않았으면 배정된 차량 가운데 가장 작은 정원 */
    static int capacity(ConfigSnapshot cfg, String id, List<String> agents) {
        int least = agents.stream().map(cfg.agents()::get).mapToInt(Agent::passengerCapacity).min().orElse(0);
        return Docs.get(cfg.services().get(id), "pbvRoute", "minPassengerCapacity") instanceof Number n ? Math.min(n.intValue(), least) : least;
    }

    static String key(String serviceId, Instant departure) {
        var t = departure.atZone(KST);
        return serviceId + "/" + DateTimeFormatter.ofPattern(t.getSecond() == 0 ? "yyyyMMdd-HHmm" : "yyyyMMdd-HHmmss").format(t);
    }

    private static List<Visit> visits(List<Offset> offsets, Instant dep) {
        List<Visit> out = new ArrayList<>();
        for (Offset o : offsets) out.add(new Visit(out.size(), o.stopId, o.name, dep.plusSeconds(o.arrive), o.depart < 0 ? null : dep.plusSeconds(o.depart)));
        return out;
    }

    /** 차량마다 속도가 다르면 가장 느린 차량이 도는 시간으로 본다 */
    private static Agent slowest(ConfigSnapshot cfg, List<String> agents) {
        return agents.stream().map(cfg.agents()::get).min(Comparator.comparingDouble(Agent::maxSpeedKph)).orElseThrow();
    }

    /** 정류장마다 가장 빨리 떠날 수 있는 때를 분 단위로 올려 시각표로 삼는다. 올린 만큼은 다음 정류장의 시각에 쌓지 않는다. */
    private List<Offset> offsets(ConfigSnapshot cfg, String id, Agent a) {
        if (offsetsOf != cfg) offsets.clear();
        offsetsOf = cfg;
        return offsets.computeIfAbsent(id + "/" + a.maxSpeedKph(), k -> {
            Mission m = new Mission();
            expand(m, cfg, id, List.of(Instant.EPOCH), List.of(a.id()), 1);
            List<Step> trip = m.tasks.stream().flatMap(t -> t.steps.stream()).filter(s -> s.trip() != null).toList();
            List<Offset> out = new ArrayList<>();
            double x = trip.getFirst().x(), y = trip.getFirst().y();
            long ms = 0;
            boolean started = false;
            for (int i = 0; i < trip.size(); i++) {
                Step s = trip.get(i);
                if (s.type() == Step.Type.MOVE) {
                    if (started) ms += time(x, y, trip, i, a);
                    x = s.x();
                    y = s.y();
                    if (s.stopId() != null) out.add(new Offset(s.stopId(), s.label(), ms / 1000, -1));
                } else if (s.type() == Step.Type.WAIT_DEPART) {
                    Offset o = out.removeLast();
                    out.add(new Offset(o.stopId, o.name, o.arrive, Math.ceilDiv(ms, 60_000) * 60));
                    started = true;
                } else if (started && s.type() != Step.Type.WAIT_UNTIL) {
                    ms += time(x, y, trip, i, a);
                }
            }
            return List.copyOf(out);
        });
    }

    private long time(double x, double y, List<Step> steps, int i, Agent a) {
        return Duration.between(Instant.EPOCH, travel.finish(Instant.EPOCH, x, y, steps, i, i + 1, a)).toMillis();
    }

    private interface Group {
        void of(List<Instant> times, List<String> agents, double headway);
    }

    /** 운영 시간의 출발 시각을 배정된 차량이 같은 것끼리 묶는다. */
    private void groups(ConfigSnapshot cfg, String id, LocalDate date, Instant after, Group out) {
        Map<String, Object> svc = cfg.services().get(id);
        if (svc == null || !"pbv-route".equals(svc.get("serviceType"))) return;
        double headway = Docs.num(Docs.get(svc, "pbvRoute", "headwayMin"));
        for (Map<String, Object> h : Docs.maps(svc, "hours")) {
            if (!ConfigSnapshot.strings(h.get("days")).contains(ConfigSnapshot.day(date))) continue;
            int from = ConfigSnapshot.minutes(h.get("from")), to = ConfigSnapshot.minutes(h.get("to"));
            List<Instant> times = new ArrayList<>();
            List<String> agents = List.of();
            for (int i = 0; from + headway * i <= to + 1e-6; i++) {
                long sec = Math.round((from + headway * i) * 60);
                if (sec >= 86400) break;
                LocalTime t = LocalTime.ofSecondOfDay(sec);
                Instant dep = date.atTime(t).atZone(KST).toInstant();
                if (!dep.isAfter(after)) continue;
                List<String> now = cfg.assignedAgents(id, date, t);
                if (!now.equals(agents)) {
                    if (!times.isEmpty() && !agents.isEmpty()) out.of(times, agents, headway);
                    times = new ArrayList<>();
                    agents = now;
                }
                times.add(dep);
            }
            if (!times.isEmpty() && !agents.isEmpty()) out.of(times, agents, headway);
        }
    }

    /**
     * 시각표에 없는 운행편 하나를 이 차량으로 만든다.
     *
     * @param key  차량을 바꾸는 운행편이면 그 식별자. 임시편이면 새 식별자
     * @param name 화면에 보일 이름
     */
    public Mission extra(ConfigSnapshot cfg, String id, Instant departure, String agentId, String key, String name, int run, int seq) {
        Mission m = mission(cfg, id, List.of(departure), List.of(agentId), 1, run);
        m.id += "+" + seq;
        m.extra = true;
        m.warning = null;
        m.trips.getFirst().key = key;
        m.trips.getFirst().name = name;
        m.trips.getFirst().agentId = agentId;
        return m;
    }

    /** 정류장마다 문을 닫기 시작할 시각과 떠날 시각을 시각표대로 채운다. */
    private static void schedule(Mission m, List<Offset> offsets) {
        for (Mission.Task t : m.tasks) {
            List<Step> steps = new ArrayList<>(t.steps);
            int visit = -1;
            Integer trip = null;
            for (int i = 0; i < steps.size(); i++) {
                Step s = steps.get(i);
                if (s.trip() == null) continue;
                if (!s.trip().equals(trip)) visit = -1;
                trip = s.trip();
                if (s.type() == Step.Type.MOVE && s.stopId() != null) visit++;
                if (s.type() != Step.Type.WAIT_UNTIL && s.type() != Step.Type.WAIT_DEPART) continue;
                Instant depart = m.trip(trip).departure.plusSeconds(offsets.get(visit).depart);
                steps.set(i, s.until(s.type() == Step.Type.WAIT_UNTIL ? depart.minusSeconds(CLOSE_SEC) : depart));
            }
            t.steps = steps;
        }
    }

    /** 한 회차를 도는 시간에 비해 차량이 모자라면 그 내용을, 아니면 null을 돌려준다. 서비스 에디터(scenario-editor/web/src/crew.js)도 같은 계산을 한다. */
    private String shortage(Mission m, Agent a, double headway) {
        List<Step> trip = m.tasks.stream().flatMap(t -> t.steps.stream()).filter(s -> s.trip() != null && s.trip() == 0 && s.type() != Step.Type.WAIT_UNTIL && s.type() != Step.Type.WAIT_DEPART).toList();
        if (trip.isEmpty()) return null;
        double min = Duration.between(Instant.EPOCH, travel.finish(Instant.EPOCH, trip.getFirst().x(), trip.getFirst().y(), trip, 0, trip.size(), a)).toSeconds() / 60.0;
        int need = (int) Math.min(m.trips.size(), Math.ceil(min / headway));
        long have = m.tasks.stream().mapToInt(t -> t.slot).distinct().count();
        return have >= need ? null : String.format("차량 부족: 한 회차에 약 %.0f분이 걸려 %s분 간격으로 운행하려면 %d대가 필요한데 %d대만 배정됨",
                min, headway == Math.rint(headway) ? String.valueOf((int) headway) : String.valueOf(headway), need, have);
    }

    private Map<String, Object> expand(Mission m, ConfigSnapshot cfg, String id, List<Instant> times, List<String> agents, double headway) {
        Map<String, Object> svc = cfg.services().get(id);
        Map<String, Object> block = Docs.map(svc, "pbvRoute");
        Map<String, Object> route = cfg.routes().get(Docs.str(block, "route"));
        String tplName = ConfigLoader.templateOf(svc);
        Map<String, Object> tpl = cfg.templates().get(tplName);

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("route", Docs.str(block, "route"));
        params.put("tripCount", times.size());
        params.put("vehicleCount", Math.min(agents.size(), times.size()));
        params.put("firstDepartureTime", times.getFirst());
        params.put("headwayMin", headway);
        String depot = Docs.str(block, "depot");
        params.put("depot", depot == null ? TemplateExpander.AGENT_HOME : cfg.sites().get(depot));
        params.put("minPassengerCapacity", block.getOrDefault("minPassengerCapacity", 1));
        params.put("minBatteryPct", block.getOrDefault("minBatteryPct", MIN_BATTERY_PCT));

        TemplateExpander.expand(m, tpl, params, route, Docs.num(Docs.get(cfg.zones().get(Docs.str(route, "odd")), "maxSpeedKph")));
        return tpl;
    }

    private Mission mission(ConfigSnapshot cfg, String id, List<Instant> times, List<String> agents, double headway, int run) {
        Map<String, Object> svc = cfg.services().get(id);
        Mission m = new Mission();
        Map<String, Object> tpl = expand(m, cfg, id, times, agents, headway);
        m.run = run;
        m.serviceId = id;
        m.title = Docs.str(svc, "metadata", "title");
        m.template = ConfigLoader.templateOf(svc) + "@" + Docs.str(tpl, "metadata", "version");
        m.routeId = Docs.str(svc, "pbvRoute", "route");
        m.startAt = times.getFirst();
        m.id = "R" + run + "-" + id + "-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(KST).format(m.startAt);
        m.allowedAgents = new ArrayList<>(agents);
        m.serviceOdd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        Agent a = slowest(cfg, agents);
        for (Mission.Trip t : m.trips) {
            t.key = key(id, t.departure);
            t.capacity = capacity(cfg, id, agents);
            t.visits = visits(offsets(cfg, id, a), t.departure);
        }
        schedule(m, offsets(cfg, id, a));
        m.warning = shortage(m, a, headway);
        return m;
    }
}
