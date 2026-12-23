package io.github.saint4723.mobilityops.web;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;

/**
 * 관제 화면이 부르는 API. 바꾸는 요청은 JSON 본문만 받는다. 그러면 다른 웹사이트가 이 서버에 몰래 요청을 보낼 때
 * 브라우저가 먼저 허락을 묻고, 서버는 허락하지 않는다.
 */
@RestController
@RequestMapping("/api")
public class ApiController {
    /** 좌표 원점(세종시청). 서비스 에디터의 기본값과 같다 (scenario-editor/web/src/geo.js) */
    private static final GeoFrame FRAME = new GeoFrame("demo-map", 36.4801, 127.289);

    private final PlatformService platform;
    private final FleetRegistry fleet;
    private final EventLog events;

    public ApiController(PlatformService platform, FleetRegistry fleet, EventLog events) {
        this.platform = platform;
        this.fleet = fleet;
        this.events = events;
    }

    public record Vehicle(String id, String name, String type, double[] at, long speedKph, long batteryPct, VehicleState.Mode mode, String missionId, String task) {}

    public record TripView(int no, Instant departure, Instant actualDeparture, Mission.TripState state, String agentId) {}

    public record TaskView(String id, String title, Mission.TaskState state, String agentId, int done, int steps) {}

    public record MissionView(String id, String title, String serviceId, String routeId, Mission.State state, boolean held, String warning, Instant startAt,
                              List<TripView> trips, List<TaskView> tasks) {}

    @GetMapping("/snapshot")
    public Map<String, Object> snapshot(@RequestParam(defaultValue = "0") long after) {
        return platform.read(() -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("now", platform.now());
            out.put("speed", platform.speed());
            out.put("paused", platform.paused());
            out.put("run", platform.run());
            ConfigSnapshot c = platform.config();
            Map<String, Object> cfg = new LinkedHashMap<>();
            cfg.put("version", c == null ? "" : c.loadedAt().toString());
            cfg.put("errors", platform.configErrors());
            cfg.put("notices", c == null ? List.of() : c.notices());
            out.put("config", cfg);
            out.put("vehicles", vehicles());
            out.put("missions", platform.missions().stream().map(ApiController::view).toList());
            out.put("alerts", events.openAlerts());
            out.put("events", events.after(after));
            return out;
        });
    }

    private List<Vehicle> vehicles() {
        List<Vehicle> out = new ArrayList<>();
        fleet.agents().forEach(a -> {
            VehicleState s = fleet.state(a.id());
            if (s == null) return;
            Mission mission = null;
            Mission.Task task = null;
            for (Mission m : platform.missions()) {
                if (m.state.isFinal()) continue;
                for (Mission.Task t : m.tasks) {
                    if (task == null && a.id().equals(t.agentId) && !t.state.isFinal()) {
                        mission = m;
                        task = t;
                    }
                }
            }
            out.add(new Vehicle(a.id(), a.name(), a.type(), latLon(s.x(), s.y()), Math.round(s.speedKph()), Math.round(s.batteryPct()), s.mode(),
                    mission == null ? null : mission.id, task == null ? null : task.title));
        });
        return out;
    }

    private static MissionView view(Mission m) {
        return new MissionView(m.id, m.title, m.serviceId, m.routeId, m.state, m.held, m.warning, m.startAt,
                m.trips.stream().map(t -> new TripView(t.index + 1, t.departure, t.actualDeparture, t.state, t.agentId)).toList(),
                m.tasks.stream().map(t -> new TaskView(t.id, t.title, t.state, t.agentId, t.progress, t.steps.size())).toList());
    }

    /** 지도에 그릴 노선, 구역, 거점. 설정이 바뀔 때만 다시 부른다. */
    @GetMapping("/map")
    public Map<String, Object> map() {
        ConfigSnapshot c = platform.read(platform::config);
        if (c == null) return Map.of("routes", List.of(), "zones", List.of(), "sites", List.of());
        List<Object> routes = new ArrayList<>();
        c.routes().forEach((id, r) -> {
            List<double[]> line = new ArrayList<>();
            List<Object> stops = new ArrayList<>();
            for (Map<String, Object> s : Docs.maps(r, "stops")) {
                double[] at = latLon(Docs.map(s, "location"));
                line.add(at);
                Docs.maps(s, "via").forEach(v -> line.add(latLon(v)));
                stops.add(Map.of("id", s.get("id"), "name", s.get("name"), "at", at));
            }
            if ("loop".equals(r.get("shape"))) line.add(line.getFirst());
            routes.add(Map.of("id", id, "title", String.valueOf(Docs.str(r, "metadata", "title")), "line", line, "stops", stops));
        });
        List<Object> zones = new ArrayList<>();
        c.zones().forEach((id, z) -> zones.add(Map.of("id", id, "name", String.valueOf(z.get("name")), "area", Docs.maps(z, "area").stream().map(ApiController::latLon).toList())));
        List<Object> sites = new ArrayList<>();
        c.sites().forEach((id, s) -> sites.add(Map.of("id", id, "name", s.get("name"), "at", latLon(Docs.map(s, "location")))));
        return Map.of("routes", routes, "zones", zones, "sites", sites);
    }

    private static double[] latLon(Map<String, Object> loc) {
        GeoFrame.LatLon p = FRAME.latLonOf(loc);
        return new double[] {p.lat(), p.lon()};
    }

    private static double[] latLon(double x, double y) {
        GeoFrame.LatLon p = FRAME.toLatLon(x, y);
        return new double[] {p.lat(), p.lon()};
    }

    public record ClockRequest(Double speed, Boolean paused) {}

    @PostMapping(path = "/clock", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void clock(@RequestBody ClockRequest r) {
        platform.clock(r.speed(), r.paused());
    }

    /** start: 한국 시각, 예 2027-03-02T06:00 */
    public record ResetRequest(LocalDateTime start) {}

    @PostMapping(path = "/sim/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void reset(@RequestBody ResetRequest r) {
        if (r.start() == null) throw new IllegalArgumentException("시작 시각을 넣어 주세요");
        platform.reset(r.start());
    }

    @PostMapping(path = "/config/reload", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void reload(@RequestBody Map<String, Object> ignored) {
        platform.reloadConfig();
    }

    @PostMapping(path = "/vehicles/{id}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void vehicle(@PathVariable String id, @PathVariable String action, @RequestBody Map<String, Object> ignored) {
        switch (action) {
            case "fault" -> platform.fault(id, true);
            case "repair" -> platform.fault(id, false);
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    @PostMapping(path = "/missions/{id}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void mission(@PathVariable String id, @PathVariable String action, @RequestBody Map<String, Object> ignored) {
        switch (action) {
            case "hold" -> platform.hold(id);
            case "resume" -> platform.resume(id);
            case "cancel" -> platform.cancel(id);
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    @PostMapping(path = "/alerts/{seq}/ack", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void ack(@PathVariable long seq, @RequestBody Map<String, Object> ignored) {
        platform.ack(seq);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> bad(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }
}
