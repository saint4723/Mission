package io.github.saint4723.mobilityops.mission;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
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

    private final Travel travel;

    public RouteMissionPlanner(Travel travel) {
        this.travel = travel;
    }

    /** date에 after 이후 출발하는 회차의 임무. 배정된 차량이 달라지는 시각에서 임무를 나눈다. */
    public List<Mission> plan(ConfigSnapshot cfg, LocalDate date, Instant after, int run) {
        List<Mission> out = new ArrayList<>();
        cfg.services().forEach((id, svc) -> {
            if (!"pbv-route".equals(svc.get("serviceType"))) return;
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
                        add(out, cfg, id, svc, times, agents, headway, run);
                        times = new ArrayList<>();
                        agents = now;
                    }
                    times.add(dep);
                }
                add(out, cfg, id, svc, times, agents, headway, run);
            }
        });
        return out;
    }

    /** 한 회차를 도는 시간에 비해 차량이 모자라면 그 내용을, 아니면 null을 돌려준다. 서비스 에디터(scenario-editor/web/src/crew.js)도 같은 계산을 한다. */
    private String shortage(Mission m, Agent a, double headway) {
        List<Step> trip = m.tasks.stream().flatMap(t -> t.steps.stream()).filter(s -> s.trip() != null && s.trip() == 0 && s.type() != Step.Type.WAIT_UNTIL).toList();
        if (trip.isEmpty()) return null;
        double min = Duration.between(Instant.EPOCH, travel.finish(Instant.EPOCH, trip.getFirst().x(), trip.getFirst().y(), trip, 0, trip.size(), a)).toSeconds() / 60.0;
        int need = (int) Math.min(m.trips.size(), Math.ceil(min / headway));
        long have = m.tasks.stream().mapToInt(t -> t.slot).distinct().count();
        return have >= need ? null : String.format("차량 부족: 한 회차에 약 %.0f분이 걸려 %s분 간격으로 운행하려면 %d대가 필요한데 %d대만 배정됨",
                min, headway == Math.rint(headway) ? String.valueOf((int) headway) : String.valueOf(headway), need, have);
    }

    private void add(List<Mission> out, ConfigSnapshot cfg, String id, Map<String, Object> svc, List<Instant> times, List<String> agents, double headway, int run) {
        if (times.isEmpty() || agents.isEmpty()) return;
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
        params.put("minPassengerCapacity", block.get("minPassengerCapacity"));
        params.put("minBatteryPct", block.get("minBatteryPct"));

        Mission m = new Mission();
        m.run = run;
        m.serviceId = id;
        m.title = Docs.str(svc, "metadata", "title");
        m.template = tplName + "@" + Docs.str(tpl, "metadata", "version");
        m.routeId = Docs.str(block, "route");
        m.startAt = times.getFirst();
        m.id = "R" + run + "-" + id + "-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(KST).format(m.startAt);
        m.allowedAgents = new ArrayList<>(agents);
        m.serviceOdd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        TemplateExpander.expand(m, tpl, params, route, Docs.num(Docs.get(cfg.zones().get(Docs.str(route, "odd")), "maxSpeedKph")));
        // 차량마다 속도가 다르면 가장 느린 차량이 도는 시간으로 본다
        m.warning = shortage(m, agents.stream().map(cfg.agents()::get).min(Comparator.comparingDouble(Agent::maxSpeedKph)).orElseThrow(), headway);
        out.add(m);
    }
}
