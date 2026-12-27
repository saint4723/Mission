package io.github.saint4723.mobilityops.web;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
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
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.engine.SeatBook;
import io.github.saint4723.mobilityops.engine.Turns;
import io.github.saint4723.mobilityops.event.Crossing;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.InfraFault;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.notify.OperatorWebhook;
import io.github.saint4723.mobilityops.road.RoadNetwork;

/**
 * 관제 화면이 부르는 API. 바꾸는 요청은 JSON 본문만 받는다. 그러면 다른 웹사이트가 이 서버에 몰래 요청을 보낼 때
 * 브라우저가 먼저 허락을 묻고, 서버는 허락하지 않는다.
 */
@Primary // 시뮬레이션 화면의 것(trial 모듈)과 가린다
@RestController
@RequestMapping("/api")
public class ApiController {
    /** 좌표 원점(세종시청). 서비스 에디터의 기본값과 같다 (scenario-editor/web/src/geo.js) */
    private static final GeoFrame FRAME = ConfigSnapshot.FRAME;
    /** 이보다 많이 늦어야 지연으로 본다 */
    private static final long LATE_SEC = 180;
    private static final double CAR_KPH = 50, WALK_KPH = 6; // 지도에 길을 그릴 때만 쓴다

    private final PlatformService platform;
    private final FleetRegistry fleet;
    private final EventLog events;
    private final Travel travel;
    private final OperatorWebhook webhook;

    public ApiController(PlatformService platform, FleetRegistry fleet, EventLog events, Travel travel, OperatorWebhook webhook) {
        this.webhook = webhook;
        this.travel = travel;
        this.platform = platform;
        this.fleet = fleet;
        this.events = events;
    }

    /** 한 번도 연결된 적이 없는 차량은 위치, 속도, 배터리, 상태가 null */
    public record Vehicle(String id, String name, String type, PlatformService.Connection connection, double[] at, Long speedKph, Long batteryPct, VehicleState.Mode mode, String missionId, String task,
                          int seats, Integer passengers, VehicleState.Form form, String hold) {}

    /** key: 운행편 식별자. sold: 판 좌석, waiting: 대기, onboard: 타고 있는 예약 승객. stop: 서 있는 정류장이나 다음 정류장 */
    public record TripView(int no, String key, String name, Instant departure, Instant actualDeparture, Mission.TripState state, String agentId, int capacity, int sold, int waiting, int onboard, String stop) {}

    public record TaskView(String id, String title, Mission.TaskState state, String agentId, int done, int steps) {}

    /** requestedAt: 요청을 받은 때. 노선 임무이면 null. lockerStuck: 사람이 보관함에서 하는 인계가 풀리지 않아 운영자가 확인해야 하는지 */
    public record MissionView(String id, String title, String serviceId, String routeId, Mission.State state, boolean held, String warning, Instant startAt, Instant requestedAt,
                              List<TripView> trips, List<TaskView> tasks, DeliveryView delivery, CallView call, RelayView relay, List<double[]> line, String track, List<ContactView> contacts, List<String> changes, boolean lockerStuck) {}

    /** 사람과 만나 화물을 넘기거나 태우는 곳. code: 현장요원이나 거점 직원이 쓸 코드. 고객의 코드는 보이지 않는다 */
    public record ContactView(String who, Mission.Contact.Phase phase, String declaredBy, Boolean observed, boolean escalated, Instant waitUntil, String code) {}

    /** at: 화물이 차량이 아니라 중계거점이나 보관함에 있을 때 그 이름. ridingIn: 화물을 실은 로봇이 타고 있는 PBV */
    /** run: 간선으로 쓰는 노선 운행편. trouble: 물품이 어디 있는지 사람이 확인해야 하는 까닭. staffWork: 정류장에 선 운행편에서 현장요원이 싣거나 꺼내는 중 */
    public record RelayView(String method, String methodName, List<String> hubs, List<String> agents, String holder, String at, String ridingIn, String run, String trouble, boolean staffWork) {}

    /** deadline: 탑승 예정 시각, eta: 지금 가고 있는 탑승지나 하차지에 도착할 시각 */
    public record CallView(double[] pickup, double[] destination, int passengers, boolean reserved, Instant deadline, Instant eta, int pickupMovedM, int dropoffMovedM,
                           boolean onboard, boolean stranded, Instant boardedAt, Mission.Result result, Instant finishedAt, boolean onHold, boolean endEarly, Mission.Assist assist) {}

    /** eta: 전달을 마칠 것으로 보이는 시각. priority: 정한 우선순위, level: 오래 기다려 올라간 것까지 셈한 지금의 우선순위. waiting: 차량을 기다리는 중인지 */
    public record DeliveryView(double[] pickup, String pickupName, double[] destination, double weightKg, String size, String temperature, String handoverMethod,
                               Instant deadline, Instant eta, boolean loaded, boolean noShow, Mission.Result result, Instant finishedAt, List<OrderView> orders, List<CellView> cells,
                               boolean pbv, Integer compartment, int priority, int level, boolean waiting) {}

    /** 이 배송이 잡아 둔 무인보관함 칸. use: 보내는 칸, 받는 칸, 되돌려 놓은 칸. keepUntil: 이때까지 꺼내야 함 */
    public record CellView(String use, String place, boolean full, Instant keepUntil) {}

    /** 가맹점에 낸 주문. no로 가리킨다 */
    public record OrderView(int no, String store, String items, Mission.StoreOrder.OrderState state, int cookMin, Instant readyAt, String reason, boolean loaded) {}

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
            cfg.put("webhook", !webhook.on() ? "운영자 알림을 메신저로 보내지 않음" : webhook.problem() == null ? "운영자 알림을 메신저로 보냄" : "운영자 알림을 메신저로 보내지 못함: " + webhook.problem());
            out.put("config", cfg);
            out.put("services", services());
            out.put("vehicles", vehicles());
            out.put("missions", platform.missions().stream().map(this::view).toList());
            out.put("incidents", platform.incidents().stream().map(this::view).toList());
            out.put("infra", infra());
            out.put("alerts", events.openAlerts());
            out.put("events", events.after(after));
            return out;
        });
    }

    /** 이동형 인프라 한 대. fault: 처리 중인 장애. 없으면 null */
    public record InfraView(String id, String name, double[] at, boolean linked, boolean enabled, FaultView fault) {}

    public record FaultView(int no, String code, String log, Instant at, boolean authority, boolean restarting, Boolean restarted, String worker, Instant dispatchedAt, String workerToken,
                            boolean working, Boolean fixed, String report) {}

    private List<InfraView> infra() {
        if (platform.config() == null) return List.of();
        return platform.config().infra().values().stream().map(u -> {
            String id = Docs.str(u, "id");
            InfraFault f = platform.infraFaults().stream().filter(x -> x.infraId.equals(id)).findFirst().orElse(null);
            return new InfraView(id, Docs.str(u, "name"), latLon(Docs.map(u, "location")), platform.infraLinked(id), !Boolean.FALSE.equals(u.get("enabled")),
                    f == null ? null : new FaultView(f.no, f.code, f.log, f.at, f.authority, f.restartAskedAt != null, f.restarted, f.worker, f.dispatchedAt, viewer() ? null : f.workerToken, f.isWorking(), f.fixed, f.report));
        }).toList();
    }

    @PostMapping(path = "/infra-faults/{no}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void interveneInfra(@PathVariable int no, @PathVariable String action, @RequestBody Intervention q) {
        platform.interveneInfra(no, action, action.equals("dispatch") ? q.worker() : q.report());
    }

    /** 시뮬레이션의 고장 시험 */
    @PostMapping(path = "/infra/{id}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void infraUnit(@PathVariable String id, @PathVariable String action, @RequestBody Map<String, Object> ignored) {
        switch (action) {
            case "fault" -> platform.infraFault(id, SimulatorLink.HARDWARE);
            case "fault-software" -> platform.infraFault(id, SimulatorLink.SOFTWARE);
            case "repair" -> platform.infraFault(id, null);
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    /** cargo: 이 차량에 어떻게 할지 정할 화물이 있는지. movable: 그 화물을 다른 로봇에 옮겨 실을 수 있는지. riding: 승객이 타고 있을 수 있는지. handover: 사람이 확인해 끝낼 수 있는 인계 문제인지 */
    public record IncidentView(int no, String agentId, String missionId, String type, String what, String code, Instant at, boolean stopAsked, String diagnosis, boolean restarting, Boolean restarted,
                               String worker, Instant dispatchedAt, String workerToken, Instant workDoneAt, String report, boolean excluded, boolean cargo, boolean movable, boolean returning, boolean collecting,
                               boolean transferring, boolean riding, boolean handover, RunView run) {}

    /** 멈춘 운행편의 처분을 고를 때 볼 것. ahead: 뒤 정류장에서 기다리는 예약 승객, stopsLeft: 남은 정류장 */
    public record RunView(String name, int onboard, int ahead, int stopsLeft, Mission.Disposition choice, Instant chooseBy) {}

    private IncidentView view(Incident i) {
        Mission m = platform.missions().stream().filter(x -> !x.state.isFinal() && (i.agentId.equals(x.disposeFor) || x.id.equals(i.missionId))).max(java.util.Comparator.comparing(x -> i.agentId.equals(x.disposeFor))).orElse(null);
        boolean cargo = m != null && i.agentId.equals(m.disposeFor);
        return new IncidentView(i.no, i.agentId, i.missionId, i.type, i.what, i.code, i.at, i.stopAskedAt != null, i.diagnosis, i.restartAskedAt != null, i.restarted, i.worker, i.dispatchedAt,
                viewer() ? null : i.workerToken, i.workDoneAt, i.report, i.excluded, cargo, cargo && m.relay == null && !m.delivery.returning, cargo && m.returnWhenRepaired, i.collecting != null, i.transferring != null,
                m != null && m.delivery == null && (m.call == null || m.call.onboard || m.call.stranded), i.contact != null, run(i));
    }

    private RunView run(Incident i) {
        MissionEngine.Stopped s = platform.stopped(i);
        if (s == null) return null;
        Mission.Trip t = s.run().trip();
        SeatBook.Count n = platform.seats().count(t.key);
        return new RunView(t.label(), n.onboard(), n.ahead(), t.visits.size() - s.run().departed() - (s.run().at() >= 0 ? 1 : 0), s.choice(), s.chooseBy());
    }

    /** worker: 출동할 현장요원, report: 조치 내용. 필요한 조치에만 넣는다 */
    public record Intervention(String worker, String report) {}

    @PostMapping(path = "/incidents/{no}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void intervene(@PathVariable int no, @PathVariable String action, @RequestBody Intervention q) {
        platform.intervene(no, action, action.equals("dispatch") ? q.worker() : q.report());
    }

    /** STOPPING: 중지했지만 떠난 회차나 받은 요청이 남음. CLOSED: 운영 시간이 아님. NO_LINK: 배정된 차량이 모두 연결되지 않음 */
    public enum ServiceState { RUNNING, STOPPING, STOPPED, CLOSED, NO_VEHICLE, NO_LINK }

    /** agents: 지금 배정된 차량. going: 하고 있는 회차나 요청 수. trips, done: 노선의 오늘 회차 수와 마친 수. next: 다음 출발. lateMin: 가장 늦은 회차나 요청이 늦은 시간(분), 늦지 않으면 0 */
    public record ServiceView(String id, String title, String type, ServiceState state, String note, List<String> agents, long going, long trips, long done, Instant next, long lateMin, List<Shop> shops) {}

    /** token: 가맹점 화면의 열쇠. 조회만 하는 사람에게는 null */
    public record Shop(String name, String token) {}

    private List<ServiceView> services() {
        ConfigSnapshot c = platform.config();
        if (c == null) return List.of();
        ZonedDateTime at = platform.now().atZone(RouteMissionPlanner.KST);
        List<ServiceView> out = new ArrayList<>();
        c.services().forEach((id, s) -> {
            List<Mission> mine = platform.missions().stream().filter(m -> m.serviceId.equals(id)).toList();
            List<Mission.Trip> trips = mine.stream().flatMap(m -> m.trips.stream()).filter(t -> !t.released && t.departure.atZone(RouteMissionPlanner.KST).toLocalDate().equals(at.toLocalDate())).toList();
            long going = mine.stream().filter(m -> m.request() != null && !m.state.isFinal()).count() + trips.stream().filter(t -> t.state == Mission.TripState.RUNNING).count();
            List<String> agents = c.assignedAgents(id, at.toLocalDate(), at.toLocalTime());
            Instant stopped = platform.stoppedAt(id), next = trips.stream().filter(t -> t.state == Mission.TripState.PLANNED).map(t -> t.departure).min(Instant::compareTo).orElse(null);
            String closed = ConfigSnapshot.closed(s, at);
            ServiceState state = stopped != null ? going > 0 ? ServiceState.STOPPING : ServiceState.STOPPED : going > 0 ? ServiceState.RUNNING
                    : closed != null ? ServiceState.CLOSED : agents.isEmpty() ? ServiceState.NO_VEHICLE : platform.unlinked(id) ? ServiceState.NO_LINK : ServiceState.RUNNING;
            out.add(new ServiceView(id, String.valueOf(Docs.str(s, "metadata", "title")), Docs.str(s, "serviceType"), state, state == ServiceState.CLOSED ? closed : null, agents, going,
                    trips.size(), trips.stream().filter(t -> t.state == Mission.TripState.COMPLETED).count(), next, lateMin(mine, trips),
                    platform.shops().stream().filter(x -> x.serviceId().equals(id)).map(x -> new Shop(x.name(), viewer() ? null : x.token())).toList()));
        });
        return out;
    }

    private long lateMin(List<Mission> missions, List<Mission.Trip> trips) {
        Instant now = platform.now();
        long sec = 0;
        for (Mission.Trip t : trips) {
            if (t.state == Mission.TripState.PLANNED) sec = Math.max(sec, Duration.between(t.departure, now).toSeconds());
            if (t.state == Mission.TripState.RUNNING) sec = Math.max(sec, Duration.between(t.departure, t.actualDeparture).toSeconds());
        }
        for (Mission m : missions) {
            Mission.Request r = m.request();
            if (r == null || m.state.isFinal() || r.result != null || m.call != null && m.call.boardedAt != null || m.delivery != null && m.delivery.returning) continue;
            Instant arrived = m.call == null ? null : m.call.arrivedAt; // 차량이 와서 승객을 기다리는 중이면 도착한 때로 본다
            Instant at = arrived != null ? arrived : platform.eta(m);
            sec = Math.max(sec, Duration.between(r.deadline, at == null ? now : at).toSeconds());
        }
        return sec > LATE_SEC ? sec / 60 : 0;
    }

    private List<Vehicle> vehicles() {
        List<Vehicle> out = new ArrayList<>();
        fleet.agents().forEach(a -> {
            VehicleState s = fleet.state(a.id());
            if (s == null) {
                out.add(new Vehicle(a.id(), a.name(), a.type(), platform.connection(a.id()), null, null, null, null, null, null, a.passengerCapacity(), null, null, null));
                return;
            }
            Mission mission = null;
            Mission.Task task = null;
            for (Mission m : platform.missions()) {
                if (m.state.isFinal()) continue;
                for (Mission.Task t : m.tasks) {
                    if ((task == null || task.state == Mission.TaskState.WAITING && t.state != Mission.TaskState.WAITING && m != mission) && a.id().equals(t.agentId) && !t.state.isFinal()) {
                        mission = m;
                        task = t;
                    }
                }
            }
            out.add(new Vehicle(a.id(), a.name(), a.type(), platform.connection(a.id()), latLon(s.x(), s.y()), Math.round(s.speedKph()), Math.round(s.batteryPct()), s.mode(),
                    mission == null ? null : mission.id, task == null ? null : task.title, a.passengerCapacity(), s.passengers(), s.form(), s.hold()));
        });
        return out;
    }

    private MissionView view(Mission m) {
        return new MissionView(m.id, m.title, m.serviceId, m.routeId, m.state, m.held, m.warning, m.startAt,
                m.request() == null ? null : m.request().requestedAt == null ? m.startAt : m.request().requestedAt,
                m.trips.stream().filter(t -> !t.released || t.name == null).map(t -> view(m, t)).toList(),
                m.tasks.stream().map(t -> new TaskView(t.id, t.title, t.state, t.agentId, t.progress, t.steps.size())).toList(), view(m, m.delivery), view(m, m.call), relay(m), m.state.isFinal() ? null : line(m), m.request() == null || viewer() ? null : m.request().token,
                m.contacts.values().stream().map(c -> new ContactView(c.who, c.phase, c.declaredBy, c.observed, c.escalated, c.phase == Mission.Contact.Phase.ARRIVED ? c.waitUntil : null, c.staff && !m.state.isFinal() && !viewer() ? c.code : null)).toList(), Stream.of("destination", "pickup", "via").filter(w -> MissionEngine.canChange(m, w)).toList(),
                !m.state.isFinal() && Lockers.DESK.stream().map(m.contacts::get).anyMatch(c -> c != null && c.escalated && c.phase != Mission.Contact.Phase.DONE));
    }

    private TripView view(Mission m, Mission.Trip t) {
        SeatBook.Count n = t.key == null ? new SeatBook.Count(0, 0, 0, 0) : platform.seats().count(t.key);
        String stop = null;
        if (t.state == Mission.TripState.RUNNING && t.key != null) {
            MissionEngine.RunStatus s = MissionEngine.status(m, t);
            if (s.at() >= 0) stop = t.visits.get(s.at()).name() + "에 정차";
            else if (s.departed() < t.visits.size()) stop = "다음 " + t.visits.get(s.departed()).name();
        }
        return new TripView(t.index + 1, t.key, t.label(), t.departure, t.actualDeparture, t.state, t.agentId, t.capacity, n.sold(), n.waiting(), n.onboard(), stop);
    }

    /** 보기만 하는 계정에는 문을 열 수 있는 코드도, 코드가 나오는 고객 화면의 열쇠도 주지 않는다 */
    private static boolean viewer() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who != null && who.getAuthorities().stream().anyMatch(a -> "ROLE_VIEWER".equals(a.getAuthority()));
    }

    private DeliveryView view(Mission m, Mission.Delivery d) {
        if (d == null) return null;
        return new DeliveryView(latLon(d.pickupX, d.pickupY), d.pickupName, latLon(d.destX, d.destY), d.weightKg, d.size, d.temperature, d.handoverMethod,
                d.deadline, m.state.isFinal() ? null : platform.eta(m), d.loaded, d.noShow, d.result, d.finishedAt, orders(d), m.state.isFinal() ? List.of()
                : d.cells().stream().map(c -> new CellView(c == d.from ? "보내는 칸" : c == d.to ? "받는 칸" : "되돌려 놓은 칸", c.place(), c.full, c.full ? c.keepUntil : null)).toList(), d.pbv, d.compartment,
                d.priority, Turns.level(m, platform.now()), Turns.waits(m));
    }

    private static List<OrderView> orders(Mission.Delivery d) {
        List<Mission.StoreOrder> all = d.orders();
        return IntStream.range(0, all.size()).mapToObj(i -> {
            Mission.StoreOrder o = all.get(i);
            return new OrderView(i, o.name, o.items, o.state, o.cookMin, o.readyAt, o.reason, o.loaded);
        }).toList();
    }

    /** 요청의 출발지에서 목적지까지 지나갈 길. 노선 임무이면 null */
    private List<double[]> line(Mission m) {
        Mission.Request r = m.request();
        if (r == null) return null;
        List<double[]> at = new ArrayList<>();
        at.add(new double[] {r.pickupX, r.pickupY});
        if (m.relay != null) m.relay.hubs.forEach(h -> at.add(new double[] {h.x(), h.y()}));
        at.add(new double[] {r.destX, r.destY});
        List<double[]> out = new ArrayList<>();
        for (int i = 1; i < at.size(); i++) {
            // 연계 배송의 마지막은 로봇이 걷는다. 처음은 직접 환적이면 PBV가, 아니면 로봇이 나른다
            boolean car = m.relay == null ? m.call != null : i < at.size() - 1 && (i > 1 || "direct".equals(m.relay.method));
            road(out, car ? RoadNetwork.Mode.CAR : RoadNetwork.Mode.WALK, at.get(i - 1), at.get(i));
        }
        return out;
    }

    private void road(List<double[]> out, RoadNetwork.Mode mode, double[] from, double[] to) {
        RoadNetwork.Route r = travel.route(mode, mode == RoadNetwork.Mode.CAR ? CAR_KPH : WALK_KPH, from[0], from[1], to[0], to[1]);
        for (int i = out.isEmpty() ? 0 : 1; i < r.x().length; i++) out.add(latLon(r.x()[i], r.y()[i]));
    }

    private static double[] xy(Map<String, Object> loc) {
        return new double[] {Docs.num(loc.get("x")), Docs.num(loc.get("y"))};
    }

    private static RelayView relay(Mission m) {
        if (m.relay == null) return null;
        return new RelayView(m.relay.method, RelayPlanner.label(m.relay.method), m.relay.hubs.stream().map(Mission.HubStop::name).toList(),
                m.tasks.stream().filter(t -> t.agentId != null).map(t -> t.agentId).distinct().toList(), m.relay.holder, m.relay.heldAt, m.relay.ridingIn,
                m.relay.ride == null ? null : m.relay.ride.name == null ? "운행편을 찾는 중" : m.relay.ride.name, m.relay.ride == null ? null : m.relay.ride.trouble, !m.state.isFinal() && MissionEngine.staffWork(m) != null);
    }

    private CallView view(Mission m, Mission.Call c) {
        if (c == null) return null;
        return new CallView(latLon(c.pickupX, c.pickupY), latLon(c.destX, c.destY), c.passengers, c.reservedAt != null, c.deadline, m.state.isFinal() ? null : platform.eta(m),
                c.pickupMovedM, c.dropoffMovedM, c.onboard, c.stranded, c.boardedAt, c.result, c.finishedAt, c.onHold, c.endEarly, c.assist);
    }

    /** 지도에 그릴 노선, 구역, 거점. 설정이 바뀔 때만 다시 부른다. */
    /** 운행 기록의 종류마다, 역할분담 문서에서 기관 사이를 건너는 메시지 */
    @GetMapping("/crossings")
    public Map<String, List<Crossing>> crossings() {
        return Crossing.OF;
    }

    @GetMapping("/map")
    public Map<String, Object> map() {
        ConfigSnapshot c = platform.read(platform::config);
        if (c == null) return Map.of("routes", List.of(), "zones", List.of(), "sites", List.of(), "deliveries", List.of(), "calls", List.of(), "relays", List.of(), "hubs", List.of(), "lines", List.of());
        List<Object> routes = new ArrayList<>();
        c.routes().forEach((id, r) -> {
            List<Object> stops = new ArrayList<>();
            List<double[]> at = new ArrayList<>();
            for (Map<String, Object> s : Docs.maps(r, "stops")) {
                at.add(xy(Docs.map(s, "location")));
                Docs.maps(s, "via").forEach(v -> at.add(xy(v)));
                stops.add(Map.of("id", s.get("id"), "name", s.get("name"), "at", latLon(Docs.map(s, "location"))));
            }
            if ("loop".equals(r.get("shape"))) at.add(at.getFirst());
            if ("round-trip".equals(r.get("shape"))) { // 돌아오는 길은 반대편 차로이거나 다른 정류장이다
                List<double[]> back = new ArrayList<>();
                for (Map<String, Object> s : Docs.maps(r, "returnStops")) {
                    back.add(xy(Docs.map(s, "location")));
                    Docs.maps(s, "via").forEach(v -> back.add(xy(v)));
                }
                at.addAll(back.isEmpty() ? List.copyOf(at).reversed() : back);
            }
            List<double[]> line = new ArrayList<>();
            for (int i = 1; i < at.size(); i++) road(line, RoadNetwork.Mode.CAR, at.get(i - 1), at.get(i));
            routes.add(Map.of("id", id, "title", String.valueOf(Docs.str(r, "metadata", "title")), "line", line, "stops", stops));
        });
        List<Object> zones = new ArrayList<>();
        c.zones().forEach((id, z) -> zones.add(Map.of("id", id, "name", String.valueOf(z.get("name")), "area", Docs.maps(z, "area").stream().map(ApiController::latLon).toList())));
        List<Object> sites = new ArrayList<>();
        c.sites().forEach((id, s) -> sites.add(Map.of("id", id, "name", s.get("name"), "at", latLon(Docs.map(s, "location")))));
        List<Object> deliveries = new ArrayList<>(); // 배송 요청을 받을 서비스와 고를 수 있는 값
        c.services().forEach((id, s) -> {
            boolean pbv = "pbv-delivery".equals(s.get("serviceType"));
            if (!pbv && !"robot-delivery".equals(s.get("serviceType"))) return;
            Map<String, Object> b = DeliveryPlanner.block(s);
            Map<String, Object> d = new LinkedHashMap<>(Map.of("id", id, "title", String.valueOf(Docs.str(s, "metadata", "title")), "area", Docs.maps(s, "area").stream().map(ApiController::latLon).toList(),
                    "hubs", ConfigSnapshot.strings(b.get("hubs")).stream().map(h -> Map.of("id", h, "name", c.sites().get(h).get("name"))).toList(),
                    "maxWeightKg", b.get("maxWeightKg"), "sizes", b.get("sizes"), "temperatures", DeliveryPlanner.temperatures(b), "handoverMethods", b.get("handoverMethods"),
                    "stores", Docs.maps(b, "stores").stream().map(x -> Map.of("id", x.get("id"), "name", x.get("name"), "at", latLon(Docs.map(x, "location")))).toList(),
                    "lockers", Lockers.of(c, id).stream().map(l -> Map.of("id", l.get("id"), "name", l.get("name"), "at", latLon(Docs.map(l, "location")))).toList()));
            d.put("type", s.get("serviceType"));
            d.put("noStop", Docs.maps(b, "noStopZones").stream().map(z -> Map.of("name", z.get("name"), "area", Docs.maps(z, "area").stream().map(ApiController::latLon).toList())).toList());
            deliveries.add(d);
        });
        List<Object> calls = new ArrayList<>(); // 호출을 받을 서비스
        c.services().forEach((id, s) -> {
            if (!"drt".equals(s.get("serviceType"))) return;
            Map<String, Object> b = Docs.map(s, "drt");
            calls.add(Map.of("id", id, "title", String.valueOf(Docs.str(s, "metadata", "title")), "area", Docs.maps(s, "area").stream().map(ApiController::latLon).toList(),
                    "noStop", Docs.maps(b, "noStopZones").stream().map(z -> Map.of("name", z.get("name"), "area", Docs.maps(z, "area").stream().map(ApiController::latLon).toList())).toList(),
                    "maxPartySize", b.getOrDefault("maxPartySize", 99), "advanceBookingMin", b.getOrDefault("advanceBookingMin", 0)));
        });
        List<Object> relays = new ArrayList<>(); // 연계 배송 요청을 받을 서비스
        Set<String> used = new LinkedHashSet<>();
        c.services().forEach((id, s) -> {
            if (!"relay-delivery".equals(s.get("serviceType"))) return;
            Map<String, Object> b = Docs.map(s, "relayDelivery");
            used.addAll(ConfigSnapshot.strings(b.get("relayHubs")));
            relays.add(Map.of("id", id, "title", String.valueOf(Docs.str(s, "metadata", "title")), "area", Docs.maps(s, "area").stream().map(ApiController::latLon).toList(),
                    "methods", RelayPlanner.methods(b.get("transferMethods")).stream().map(m -> Map.of("id", m, "name", RelayPlanner.METHOD.get(m))).toList(),
                    "maxWeightKg", b.get("maxWeightKg"), "sizes", b.get("sizes"), "temperatures", DeliveryPlanner.temperatures(b), "handoverMethods", b.get("handoverMethods")));
        });
        List<Object> hubs = used.stream().map(c.relayHubs()::get).map(h -> (Object) Map.of("name", h.get("name"), "at", latLon(Docs.map(h, "location")),
                "methods", RelayPlanner.methods(h.get("methods")).stream().map(RelayPlanner.METHOD::get).toList(), "capacity", h.getOrDefault("capacity", 1))).toList();
        List<Object> lines = new ArrayList<>(); // 좌석을 예약할 노선 서비스
        c.services().forEach((id, s) -> {
            if ("pbv-route".equals(s.get("serviceType"))) lines.add(Map.of("id", id, "title", String.valueOf(Docs.str(s, "metadata", "title"))));
        });
        return Map.of("routes", routes, "zones", zones, "sites", sites, "deliveries", deliveries, "calls", calls, "relays", relays, "hubs", hubs, "lines", lines);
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

    public record LatLon(double lat, double lon) {}

    /** pickup을 주면 그곳에서, fromLocker를 주면 그 무인보관함에서, 아니면 거점 hub에서 싣는다. toLocker를 주면 destination 대신 그 보관함에 넣는다. noRecipient는 수령인이 없는 상황을 시험할 때만 true */
    public record DeliveryRequest(String serviceId, String hub, LatLon pickup, LatLon destination, Double weightKg, String size, String temperature,
                                  String handoverMethod, Integer deadlineMin, Boolean noRecipient, String fromLocker, String toLocker) {}

    @PostMapping(path = "/deliveries", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> deliver(@RequestBody DeliveryRequest r) {
        return Map.of("missionId", platform.order(new DeliveryPlanner.Request(r.serviceId(), r.hub(), point(r.pickup()), point(r.destination()), r.weightKg(), r.size(),
                r.temperature(), r.handoverMethod(), r.deadlineMin(), Boolean.TRUE.equals(r.noRecipient()), r.fromLocker(), r.toLocker())));
    }

    /** accepts: 가맹점이 저절로 받아들이는 것을 시험할 때만 true */
    public record StoreRequest(String serviceId, String store, String items, LatLon destination, String handoverMethod, Boolean accepts, String toLocker) {}

    @PostMapping(path = "/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> order(@RequestBody StoreRequest r) {
        return Map.of("missionId", platform.order(new DeliveryPlanner.Order(r.serviceId(), r.store(), r.items(), point(r.destination()), r.handoverMethod(), Boolean.TRUE.equals(r.accepts()), r.toLocker())));
    }

    /** cookMin: 조리 시간(분), reason: 받지 않는 까닭 */
    public record StoreAnswer(Integer cookMin, String reason) {}

    /** 전화로 들은 가맹점의 답을 운영자가 대신 넣는다 */
    @PostMapping(path = "/missions/{id}/orders/{no}/{answer}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void answer(@PathVariable String id, @PathVariable int no, @PathVariable String answer, @RequestBody StoreAnswer q) {
        if (answer.equals("accept")) platform.acceptOrder(id, no, q.cookMin());
        else if (answer.equals("reject")) platform.rejectOrder(id, no, q.reason());
        else throw new IllegalArgumentException("없는 답입니다: " + answer);
    }

    public record RandomRequest(String serviceId) {}

    @PostMapping(path = "/deliveries/random", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> deliverRandom(@RequestBody RandomRequest r) {
        return Map.of("missionId", platform.randomOrder(r.serviceId()));
    }

    /** method: 환적 방식. 비우면 가장 빠른 방식을 플랫폼이 고른다 */
    public record RelayRequest(String serviceId, LatLon pickup, LatLon destination, Double weightKg, String size, String temperature, String handoverMethod, Integer deadlineMin,
                               String method, Boolean noRecipient) {}

    @PostMapping(path = "/relays", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> relay(@RequestBody RelayRequest r) {
        return Map.of("missionId", platform.relay(new RelayPlanner.Request(r.serviceId(), point(r.pickup()), point(r.destination()), r.weightKg(), r.size(), r.temperature(),
                r.handoverMethod(), r.deadlineMin(), r.method() == null || r.method().isBlank() ? null : r.method(), Boolean.TRUE.equals(r.noRecipient()))));
    }

    @PostMapping(path = "/relays/random", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> relayRandom(@RequestBody RandomRequest r) {
        return Map.of("missionId", platform.randomRelay(r.serviceId()));
    }

    /** what: destination, pickup, via. locker: 자리 대신 고른 무인보관함 */
    public record ChangeRequest(String what, LatLon at, String locker) {}

    /** 운영자가 진행 중인 요청의 접점을 바꾼다 */
    @PostMapping(path = "/missions/{id}/change", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void change(@PathVariable String id, @RequestBody ChangeRequest r) {
        platform.change(id, r.what(), point(r.at()), r.locker(), true);
    }

    /** pickupTime: 예약할 때만 넣는 탑승 시각(한국 시각), 예 2027-03-02T15:00. hold: 보낼 차량이 없으면 날 때까지 기다림 */
    public record CallRequest(String serviceId, LatLon pickup, LatLon dropoff, Integer passengers, LocalDateTime pickupTime, Boolean noPassenger, Boolean hold, Mission.Assist assist) {}

    @PostMapping(path = "/calls", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> call(@RequestBody CallRequest r) {
        return Map.of("missionId", platform.call(new CallPlanner.Request(r.serviceId(), point(r.pickup()), point(r.dropoff()), r.passengers(), r.pickupTime(), Boolean.TRUE.equals(r.noPassenger()), r.assist()), Boolean.TRUE.equals(r.hold())));
    }

    @PostMapping(path = "/calls/random", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> callRandom(@RequestBody RandomRequest r) {
        return Map.of("missionId", platform.randomCall(r.serviceId()));
    }

    private static DeliveryPlanner.Point point(LatLon p) {
        if (p == null) return null;
        double[] xy = FRAME.toXY(p.lat(), p.lon());
        return new DeliveryPlanner.Point(xy[0], xy[1]);
    }

    @PostMapping(path = "/vehicles/{id}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void vehicle(@PathVariable String id, @PathVariable String action, @RequestBody Map<String, Object> body) {
        switch (action) {
            case "fault" -> platform.fault(id, SimulatorLink.HARDWARE);
            case "fault-software" -> platform.fault(id, SimulatorLink.SOFTWARE);
            case "repair" -> platform.fault(id, false);
            case "jam" -> platform.jam(id, true);
            case "unjam" -> platform.jam(id, false);
            case "hold" -> platform.holdDeparture(id, body.get("reason") instanceof String s ? s : null);
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    /** time: 임시편의 출발 시각(한국 시각, 오늘). key: 바꿀 운행편 */
    public record RunRequest(String serviceId, LocalTime time, String agentId, String key, String reason) {}

    /** 운행편 변경: 임시편 추가, 결행, 차량 교체 */
    @PostMapping(path = "/runs/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void changeRun(@PathVariable String action, @RequestBody RunRequest r) {
        switch (action) {
            case "add" -> platform.addRun(r.serviceId(), r.time(), r.agentId());
            case "cancel" -> platform.cancelRun(r.key(), r.reason());
            case "vehicle" -> platform.replaceVehicle(r.key(), r.agentId());
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    public record RandomSeats(String serviceId, Integer count) {}

    /** 시험 승객의 좌석 예약을 넣는다 */
    @PostMapping(path = "/bookings/random", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Integer> randomSeats(@RequestBody RandomSeats r) {
        return Map.of("made", platform.randomSeats(r.serviceId(), r.count() == null ? 1 : r.count()));
    }

    public record Boarding(String agentId, String code) {}

    /** 차량의 인증 단말이 읽은 승차 번호를 좌석 원장과 대조한다 */
    @PostMapping(path = "/boarding", consumes = MediaType.APPLICATION_JSON_VALUE)
    public SeatBook.Check board(@RequestBody Boarding r) {
        return platform.presentSeat(r.agentId(), r.code());
    }

    @PostMapping(path = "/services/{id}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void service(@PathVariable String id, @PathVariable String action, @RequestBody Map<String, Object> ignored) {
        switch (action) {
            case "start" -> platform.startService(id);
            case "stop" -> platform.stopService(id);
            case "restart" -> platform.restartService(id);
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    public record PriorityRequest(Integer priority) {}

    /** 차량을 기다리는 차례를 바꾼다. 고객 화면에는 없다 */
    @PostMapping(path = "/missions/{id}/priority", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void priority(@PathVariable String id, @RequestBody PriorityRequest r) {
        if (r.priority() == null) throw new IllegalArgumentException("우선순위를 골라 주세요");
        platform.prioritize(id, r.priority());
    }

    @PostMapping(path = "/missions/{id}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void mission(@PathVariable String id, @PathVariable String action, @RequestBody Map<String, Object> ignored) {
        switch (action) {
            case "hold" -> platform.hold(id);
            case "resume" -> platform.resume(id);
            case "cancel" -> platform.cancel(id);
            case "extend" -> platform.extendWait(id);
            case "locker-settle" -> platform.settleLocker(id);
            case "staff-done" -> platform.declareByStaff(id);
            case "ride-aboard", "ride-origin", "ride-arrived", "ride-recovered" -> platform.settleRide(id, action.substring(5));
            case "sender-absent" -> platform.person(id, SimulatorLink.Person.SENDER_ABSENT);
            case "forgets" -> platform.person(id, SimulatorLink.Person.FORGETS);
            case "leaves-open" -> platform.person(id, SimulatorLink.Person.LEAVES_OPEN);
            case "staff-absent" -> platform.person(id, SimulatorLink.Person.STAFF_ABSENT);
            case "staff-forgets" -> platform.person(id, SimulatorLink.Person.STAFF_FORGETS);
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
