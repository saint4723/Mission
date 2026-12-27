package io.github.saint4723.mobilityops;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.assign.Planner;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.engine.InfraDesk;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.engine.SeatBook;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.InfraFault;
import io.github.saint4723.mobilityops.mission.LinkedOrders;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.NoVehicle;
import io.github.saint4723.mobilityops.mission.Rejected;
import io.github.saint4723.mobilityops.mission.Reservation;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.store.PlatformStore;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

/**
 * 플랫폼 시계를 돌리며 모듈을 차례로 부른다: 시뮬레이터 → 차량 현황 → 임무 생성 → 실행 엔진 → 저장.
 * 화면 요청도 같은 잠금을 쓰므로 상태가 동시에 바뀌지 않는다.
 */
@Service
public class PlatformService {
    private static final Logger log = LoggerFactory.getLogger(PlatformService.class);
    private static final long TICK_MS = 200;
    public static final double MAX_SPEED = 600;
    /** 실제 시각보다 이만큼 넘게 뒤처지면(컴퓨터 절전 등) 지나간 시간을 따라잡지 않고 건너뛴다 */
    private static final Duration SKIP = Duration.ofMinutes(1);
    /** 실차가 이만큼 소식이 없으면 연결이 끊긴 것으로 본다 */
    private static final Duration SILENT = Duration.ofSeconds(30);

    /** 차량이 무엇으로 움직이는지 */
    private volatile List<Shop> shops = List.of();

    /** 보류한 호출이 차량을 기다리는 가장 긴 시간 */
    private static final Duration HOLD = Duration.ofMinutes(30);

    public enum Connection { REAL, VIRTUAL, DISCONNECTED }

    private final ConfigLoader loader;
    private final MissionEngine engine;
    private final SeatBook seats;
    private final InfraDesk infra;
    private final RouteMissionPlanner planner;
    private final Planner choices;
    private final DeliveryPlanner deliveries;
    private final CallPlanner calls;
    private final RelayPlanner relays;
    private final Travel travel;
    private final FleetRegistry fleet;
    private final SimulatorLink sim;
    private final EventLog events;
    private final PlatformStore store;
    private final TransactionTemplate tx;
    private final PlatformProperties props;
    private final TimeMode time;

    private ConfigSnapshot config;
    private List<String> configErrors = List.of();
    private Map<String, String> appliedFiles = Map.of();
    private Instant now;
    private double speed;
    private boolean paused;
    private int run;
    private LocalDate planned;
    private Map<String, Instant> stops = new HashMap<>(); // 중지한 서비스 → 중지한 때
    private Set<String> started = new TreeSet<>(); // 실제 시각 관제에서 시작한 서비스. 여기 없으면 멈춰 있다
    private boolean full; // 끝나지 않은 요청이 상한에 닿은 것을 운영자에게 알렸는지
    private final Map<String, Optional<Instant>> etas = new HashMap<>(); // 화면에 보일 도착 예상. 상태가 바뀌면 save가 비운다
    private long savedAtMs;
    private double owed; // 아직 시뮬레이션하지 않은 시간(초)

    public PlatformService(ConfigLoader loader, MissionEngine engine, SeatBook seats, InfraDesk infra, RouteMissionPlanner planner, DeliveryPlanner deliveries, CallPlanner calls, RelayPlanner relays, FleetRegistry fleet, SimulatorLink sim,
                           EventLog events, PlatformStore store, TransactionTemplate tx, Travel travel, PlatformProperties props, TimeMode time, Planner choices) {
        this.loader = loader;
        this.engine = engine;
        this.seats = seats;
        this.infra = infra;
        this.planner = planner;
        this.choices = choices;
        this.deliveries = deliveries;
        this.calls = calls;
        this.relays = relays;
        this.travel = travel;
        this.fleet = fleet;
        this.sim = sim;
        this.events = events;
        this.store = store;
        this.tx = tx;
        this.props = props;
        this.time = time;
    }

    @PostConstruct
    synchronized void open() {
        if (time.real()) {
            openReal();
            return;
        }
        var clock = store.clock();
        run = clock.map(PlatformStore.Clock::run).orElse(1);
        now = clock.map(PlatformStore.Clock::now).orElseGet(() -> kst(props.sim().start()));
        speed = clock.map(PlatformStore.Clock::speed).orElse(Math.clamp(props.sim().speed(), 1, MAX_SPEED));
        paused = clock.map(PlatformStore.Clock::paused).orElse(false);
        events.open(run);
        events.clock(now);
        engine.clock(now);
        stops = store.stops(run);
        List<VehicleState> last = store.vehicles();
        List<Mission> missions = store.missions(run, Instant.EPOCH);
        seats.open(store.reservations(run, now.minus(1, ChronoUnit.DAYS)), store.lastReservation(run));
        infra.open(store.infraFaults(run), store.lastInfraFault(run));
        apply(loader.load(), last);
        restore(missions);
        planDay();
        seats.recheck();
        save(true);
        log.info("플랫폼 시계 {} (배속 {}), 설정 폴더 {}", now.atZone(RouteMissionPlanner.KST).toLocalDateTime(), speed, loader.root());
    }

    /** 실제 시각으로 켠다. 하던 임무는 잇되 서비스는 모두 멈춰 두고, 사람이 상황을 보고 시작하게 한다. */
    private void openReal() {
        var clock = store.clock();
        boolean resumed = clock.isPresent() && clock.get().real();
        // 가상 시각으로 돌리던 임무와 차량 위치는 이어 가지 않는다. 기록은 DB에 남는다
        run = clock.map(c -> resumed ? c.run() : c.run() + 1).orElse(1);
        now = time.source().instant().truncatedTo(ChronoUnit.SECONDS);
        speed = 1;
        paused = false;
        stops = new HashMap<>();
        started = new TreeSet<>();
        events.open(run);
        events.clock(now);
        engine.clock(now);
        if (!resumed) tx.executeWithoutResult(s -> store.clearVehicles());
        List<Mission> missions = store.missions(run, now.minus(1, ChronoUnit.DAYS));
        seats.open(store.reservations(run, now.minus(1, ChronoUnit.DAYS)), store.lastReservation(run));
        infra.open(store.infraFaults(run), store.lastInfraFault(run));
        apply(loader.load(), store.vehicles());
        restore(missions);
        engine.expire();
        missions.stream().map(m -> m.serviceId).distinct().forEach(engine::release);
        planDay();
        seats.recheck();
        List<String> before = config == null || !resumed ? List.of() : clock.get().started().stream().filter(config.services()::containsKey).map(this::title).sorted().toList();
        if (!before.isEmpty()) {
            events.add("servicesStopped", EventLog.Level.ALERT, null, null, null, "서버가 다시 켜져 운행하던 서비스 " + before.size() + "개를 멈춰 둠: " + String.join(", ", before) + ". 확인하고 시작해 주세요");
        }
        save(true);
        log.info("서비스 관제를 실제 시각으로 켬, 설정 폴더 {}", loader.root());
    }

    /** 진행 중이던 임무를 되살린다. */
    private void restore(List<Mission> missions) {
        // 설정에서 빠졌더라도 진행 중인 임무는 이어 간다
        engine.restore(missions.stream().filter(m -> !m.withdrawn).filter(m -> m.state.isFinal() || m.tasks.stream().allMatch(t -> t.agentId == null || fleet.agent(t.agentId) != null && fleet.state(t.agentId) != null)).toList());
        engine.incidents().restore(store.incidents(run).stream().filter(i -> fleet.agent(i.agentId) != null).toList(), store.lastIncident(run));
        engine.missions().stream().filter(m -> m.delivery != null && m.delivery.simNoRecipient).forEach(m -> sim.person(m.id, SimulatorLink.Person.ABSENT));
        engine.missions().stream().filter(m -> m.call != null && m.call.simNoPassenger).forEach(m -> sim.person(m.id, SimulatorLink.Person.ABSENT));
        engine.missions().stream().filter(m -> m.simPerson != null).forEach(m -> sim.person(m.id, SimulatorLink.Person.valueOf(m.simPerson)));
    }

    @PreDestroy
    synchronized void close() {
        save(true);
    }

    @Scheduled(fixedRate = TICK_MS)
    void loop() {
        if (!props.sim().loop()) return;
        synchronized (this) {
            if (time.real()) {
                follow();
                return;
            }
            if (paused) return;
            owed += speed * TICK_MS / 1000;
            int sec = (int) owed;
            owed -= sec;
            advance(sec);
        }
    }

    /** 실제 시각까지 시계를 보낸다. */
    synchronized void follow() {
        Instant real = time.source().instant().truncatedTo(ChronoUnit.SECONDS);
        Duration behind = Duration.between(now, real);
        if (behind.abs().compareTo(SKIP) > 0) skip(real, behind);
        else if (behind.isPositive()) advance((int) behind.toSeconds());
    }

    /** 컴퓨터가 절전했거나 시각이 고쳐짐: 그 사이에 떠났어야 할 회차를 몰아서 보내지 않고, 지금부터 남은 회차를 새로 계획한다. */
    private void skip(Instant real, Duration behind) {
        now = real;
        events.clock(now);
        engine.clock(now);
        sim.advance(0, now, fleet);
        events.add("clockSkipped", EventLog.Level.ALERT, null, null, null, behind.isPositive()
                ? "서버가 " + behind.toMinutes() + "분 동안 멈춰 있었음. 그 사이의 회차는 운행하지 않았으므로 확인 필요" : "컴퓨터의 시각이 " + behind.negated().toMinutes() + "분 뒤로 바뀜. 시각 설정 확인 필요");
        engine.expire();
        started.forEach(engine::release);
        planDay();
        save(true);
    }

    /** 시계를 sec초 보낸다. 1초 단위로 차례로 처리한다. */
    public synchronized void advance(int sec) {
        for (int i = 0; i < sec; i++) {
            now = now.plusSeconds(1);
            events.clock(now);
            sim.advance(1, now, fleet);
            if (!today().equals(planned)) planDay();
            engine.tick(now);
            for (MissionEngine.Answer a : engine.simAnswers()) accept(a.missionId(), a.no(), null);
            for (MissionEngine.RunNotice n : engine.runNotices()) seats.notice(n.key(), n.onboard(), n.text());
            seats.tick(now, sim::has);
            infra.tick(now);
            count();
        }
        save(false);
    }

    /** 가상 차량의 탑승 인원 감지기를 흉내 낸다. */
    private void count() {
        Map<String, Integer> on = new HashMap<>();
        for (Mission m : engine.missions()) {
            if (m.state.isFinal()) continue;
            for (Mission.Trip t : m.trips) if (t.agentId != null) on.merge(t.agentId, t.state == Mission.TripState.RUNNING || t.state == Mission.TripState.PLANNED ? seats.onboard(t.key) : 0, Integer::sum);
        }
        on.forEach(sim::passengers);
    }

    private void planDay() {
        if (config == null) return;
        planned = today();
        if (time.real()) seats.forget(now.minus(1, ChronoUnit.DAYS));
        if (time.real()) engine.forget(now.minus(1, ChronoUnit.DAYS), planned.atStartOfDay(RouteMissionPlanner.KST).toInstant());
        for (Mission m : planner.plan(config, planned, now, run)) {
            if (stops.containsKey(m.serviceId) || engine.has(m.id) || covered(m)) continue;
            engine.add(m);
        }
    }

    /** 같은 서비스의 같은 회차를 이미 맡은 임무가 있으면 새로 만들지 않는다 (설정을 다시 읽었을 때). */
    private boolean covered(Mission m) {
        return engine.missions().stream().filter(o -> o.serviceId.equals(m.serviceId))
                .anyMatch(o -> o.trips.stream().filter(t -> !t.released).anyMatch(t -> m.trips.stream().anyMatch(n -> t.key == null ? n.departure.equals(t.departure) : t.key.equals(n.key))));
    }

    private LocalDate today() {
        return now.atZone(RouteMissionPlanner.KST).toLocalDate();
    }

    static Instant kst(LocalDateTime t) {
        return t.atZone(RouteMissionPlanner.KST).toInstant();
    }

    // ---------- 설정 ----------

    private boolean apply(ConfigLoader.Result r, List<VehicleState> last) {
        configErrors = r.errors();
        if (r.snapshot() == null) {
            events.add("configRejected", EventLog.Level.ALERT, null, null, null,
                    "설정 오류 " + r.errors().size() + "건" + (config == null ? ". 설정 없이 시작함" : ". 이전 설정을 그대로 씀"));
            return false;
        }
        List<Agent> agents = new ArrayList<>(r.snapshot().agents().values());
        // 운행 중인 차량은 등록에서 빠져도 임무가 끝날 때까지 남긴다
        fleet.agents().stream().filter(a -> !r.snapshot().agents().containsKey(a.id()) && engine.busy(a.id())).forEach(agents::add);
        fleet.replaceAll(agents);
        sim.retain(agents.stream().map(Agent::id).collect(Collectors.toSet()));
        for (Agent a : agents) if (!time.real() || props.virtual(a.id())) sim.place(a, last.stream().filter(s -> s.agentId().equals(a.id())).findFirst().orElse(null));
        sim.placeLockers(r.snapshot().lockers().keySet().stream().filter(id -> !time.real() || props.virtual(id)).collect(Collectors.toSet()));
        sim.placeInfra(r.snapshot().infra().keySet().stream().filter(id -> !time.real() || props.virtual(id)).collect(Collectors.toSet()));
        sim.advance(0, now, fleet);
        travel.use(r.snapshot().roads());
        config = r.snapshot();
        appliedFiles = r.files();
        if (time.real()) { // 시작을 누르기 전에는 어떤 서비스도 운행하지 않는다. 새로 생긴 서비스도 같다
            started.retainAll(config.services().keySet());
            config.services().keySet().stream().filter(id -> !started.contains(id)).forEach(id -> stops.putIfAbsent(id, now));
        }
        engine.configure(config);
        seats.configure(config, now);
        infra.configure(config);
        shops = shops(config);
        events.add("configApplied", EventLog.Level.INFO, null, null, null,
                "설정 적용: 서비스 " + config.services().size() + "개, 노선 " + config.routes().size() + "개, 차량 " + agents.size() + "대");
        return true;
    }

    /** 설정을 다시 읽는다. 진행 중인 임무는 시작할 때의 설정 그대로 두고, 아직 시작하지 않은 임무만 새 설정으로 다시 만든다. */
    public synchronized void reloadConfig() {
        if (apply(loader.load(), List.of())) {
            engine.withdrawPlanned();
            planDay();
            seats.recheck();
        }
        save(true);
    }

    // ---------- 서비스 시작과 중지 ----------

    /** 새 요청을 받지 않고 아직 떠나지 않은 회차를 내려놓는다. 이미 떠난 회차와 받은 요청은 끝까지 한다. */
    public synchronized void stopService(String id) {
        String title = title(id);
        if (stops.containsKey(id)) return;
        int left = engine.release(id);
        stops.put(id, now);
        started.remove(id);
        store.stop(run, id, now);
        events.add("serviceStopped", EventLog.Level.WARN, null, null, null, title + " 중지" + (left == 0 ? "" : ". 떠나지 않은 " + left + "개 회차를 운행하지 않음"));
        save(true);
    }

    public synchronized void startService(String id) {
        String title = title(id);
        if (stops.remove(id) == null) return;
        if (time.real()) started.add(id);
        store.start(run, id);
        events.add("serviceStarted", EventLog.Level.INFO, null, null, null, title + " 시작");
        planDay();
        save(true);
    }

    /** 저장된 설정을 다시 읽고, 이 서비스에서 아직 떠나지 않은 회차를 새로 계획한다. 설정에 오류가 있으면 아무것도 바꾸지 않는다. */
    public synchronized void restartService(String id) {
        title(id);
        ConfigLoader.Result r = loader.load();
        if (r.snapshot() == null) throw new IllegalArgumentException("저장된 설정에 오류가 " + r.errors().size() + "건 있어 다시 시작하지 않았습니다. 고친 뒤 다시 해 주세요");
        engine.release(id);
        if (stops.remove(id) != null) store.start(run, id);
        if (time.real()) started.add(id);
        apply(r, List.of());
        engine.withdrawPlanned();
        events.add("serviceRestarted", EventLog.Level.INFO, null, null, null, (config.services().containsKey(id) ? title(id) : id) + " 다시 시작");
        planDay();
        seats.recheck();
        save(true);
    }

    private String title(String id) {
        Map<String, Object> s = config == null || id == null ? null : config.services().get(id);
        if (s == null) throw new IllegalArgumentException("운행하는 설정에 없는 서비스입니다: " + id);
        return String.valueOf(Docs.str(s, "metadata", "title"));
    }

    private void accepting(String serviceId) {
        running(serviceId);
        room();
    }

    private void running(String serviceId) {
        if (stops.containsKey(serviceId)) throw new IllegalArgumentException("지금은 운행을 멈춰 요청을 받지 않습니다");
        if (unlinked(serviceId)) throw new IllegalArgumentException("지금은 연결된 차량이 없어 요청을 받지 않습니다");
    }

    /** 끝나지 않은 요청이 너무 많으면 받지 않는다. 매초 모두 따지므로 끝없이 받으면 이미 받은 요청의 배차까지 늦어진다. */
    private void room() {
        int max = props.request().maxOpen();
        long open = engine.missions().stream().filter(m -> m.request() != null && !m.state.isFinal()).count();
        if (open < max) {
            if (open < max * 0.9) full = false; // 상한 언저리에서 오르내릴 때마다 다시 알리지 않는다
            return;
        }
        if (!full) events.add("requestsFull", EventLog.Level.ALERT, null, null, null, "끝나지 않은 요청이 " + max + "건이라 새 요청을 받지 않음. 요청이 끝나면 다시 받음");
        full = true;
        throw new IllegalArgumentException("지금은 요청이 많아 새로 받지 않습니다. 잠시 뒤에 다시 해 주세요");
    }

    /** 중지한 때. 중지하지 않았으면 null */
    public Instant stoppedAt(String serviceId) {
        return stops.get(serviceId);
    }

    /** 지금 배정된 차량은 있는데 연결된 것이 하나도 없는지 */
    public boolean unlinked(String serviceId) {
        if (!time.real() || config == null) return false;
        List<String> ids = config.assignedAgents(serviceId, today(), now.atZone(RouteMissionPlanner.KST).toLocalTime());
        return !ids.isEmpty() && ids.stream().allMatch(id -> connection(id) == Connection.DISCONNECTED);
    }

    /** 이 차량이 실차로 움직이는지, 가상으로 움직이는지, 소식이 없는지 */
    public Connection connection(String agentId) {
        if (sim.has(agentId)) return Connection.VIRTUAL;
        VehicleState s = fleet.state(agentId);
        return s == null || s.at().isBefore(now.minus(SILENT)) ? Connection.DISCONNECTED : Connection.REAL;
    }

    // ---------- 시뮬레이션 조작 ----------

    private void virtualOnly() {
        if (time.real()) throw new IllegalArgumentException("서비스 관제는 실제 시각과 실제 요청으로만 움직입니다. 시뮬레이션 화면에서 해 주세요");
    }

    public synchronized void clock(Double newSpeed, Boolean pause) {
        virtualOnly();
        if (newSpeed != null) speed = Math.clamp(newSpeed, 1, MAX_SPEED);
        if (pause != null) paused = pause;
        save(true);
    }

    /** 서버를 껐다 켠 것처럼 DB에서 되살린다 (시험용). */
    synchronized void restartForTest() {
        engine.clear();
        sim.clear();
        fleet.clearStates();
        open();
    }

    /** 새 시뮬레이션을 시작한다. 이전 실행의 임무와 이벤트는 DB에 남는다. */
    public synchronized void reset(LocalDateTime start) {
        virtualOnly();
        save(true);
        run++;
        paused = false;
        stops = new HashMap<>();
        now = kst(start);
        owed = 0;
        engine.clear();
        seats.open(List.of(), 0);
        infra.open(List.of(), 0);
        sim.clear();
        fleet.clearStates();
        events.open(run);
        events.clock(now);
        engine.clock(now);
        tx.executeWithoutResult(s -> store.clearVehicles());
        apply(loader.load(), List.of());
        if (config != null && fleet.states().isEmpty()) { // 새 설정에 오류가 있어 이전 설정으로 다시 놓는다
            for (Agent a : fleet.agents()) sim.place(a, null);
            sim.advance(0, now, fleet);
        }
        planned = null;
        planDay();
        save(true);
    }

    public synchronized void fault(String agentId, boolean on) {
        fault(agentId, on ? SimulatorLink.HARDWARE : null);
    }

    /** @param code 고장 낼 때의 오류 코드. 고치면 null */
    public synchronized void fault(String agentId, String code) {
        virtualOnly();
        boolean on = code != null;
        sim.fault(agentId, code);
        sim.advance(0, now, fleet);
        events.add(on ? "simFault" : "simRepair", EventLog.Level.INFO, null, null, agentId, agentId + (on ? " 고장 발생 (시뮬레이션)" : " 수리 완료 (시뮬레이션)"));
        engine.tick(now);
        save(true);
    }

    /** 장애나 이상 상황에 관제 관리자나 현장요원이 하는 조치 */
    public synchronized void intervene(int no, String action, String text) {
        Incident i = engine.incidents().open().stream().filter(x -> x.no == no).findFirst().orElse(null);
        engine.intervene(no, action, text);
        if (i != null && action.equals("done") && connection(i.agentId) == Connection.VIRTUAL) { // 가상 차량은 스스로 고쳐졌다고 알리지 못한다
            sim.fault(i.agentId, null);
            sim.jam(i.agentId, false);
            sim.advance(0, now, fleet);
        }
        save(true);
    }

    /** @param code 이동형 인프라를 고장 낼 때의 오류 코드. 고치면 null */
    public synchronized void infraFault(String id, String code) {
        virtualOnly();
        sim.infraFault(id, code);
        events.add(code != null ? "simFault" : "simRepair", EventLog.Level.INFO, null, null, id, id + (code != null ? " 고장 발생 (시뮬레이션)" : " 수리 완료 (시뮬레이션)"));
        infra.tick(now);
        save(true);
    }

    /** 이동형 인프라의 장애에 관제 관리자나 현장요원이 하는 조치 */
    public synchronized void interveneInfra(int no, String action, String text) {
        InfraFault f = infra.faults().stream().filter(x -> x.no == no).findFirst().orElse(null);
        infra.intervene(no, action, text);
        if (f != null && action.equals("done") && sim.infra(f.infraId) != null) sim.infraFault(f.infraId, null); // 가상 장치는 스스로 고쳐졌다고 알리지 못한다
        save(true);
    }

    /** 이동형 인프라가 연결되어 있는지 */
    public boolean infraLinked(String id) {
        return sim.infra(id) != null;
    }

    public List<InfraFault> infraFaults() {
        return infra.faults();
    }

    public InfraFault infraWork(String token) {
        return infra.byWorker(token);
    }

    /** 고장 난 차량의 승객이 어떻게 할지 고른다. */
    public synchronized void chooseByPassenger(String id, Mission.Choice choice) {
        engine.chooseByPassenger(id, choice);
        save(true);
    }

    /** 승객이 보호자에게 그만 보여 준다. */
    public synchronized void stopSharing(String id) {
        engine.stopSharing(id);
        save(true);
    }

    /** 이 요청의 받는 사람이나 승객이 어떻게 행동할지 정한다. */
    public synchronized void person(String missionId, SimulatorLink.Person p) {
        virtualOnly();
        Mission m = engine.missions().stream().filter(x -> x.id.equals(missionId) && x.request() != null).findFirst().orElseThrow(() -> new IllegalArgumentException("없는 요청: " + missionId));
        m.simPerson = p.name();
        engine.dirty().add(m);
        sim.person(missionId, p);
        save(true);
    }

    // ---------- 배송 요청 ----------

    /** 배송 요청을 받아 임무로 만든다. 받을 수 없으면 이유를 담은 예외를 던진다. */
    public synchronized String order(DeliveryPlanner.Request q) {
        accepting(q.serviceId());
        save(true); // 번호를 DB에서 세므로 먼저 저장한다
        Mission m = deliveries.plan(config, q, now, run, store.requests(run, "delivery") + 1, engine.lockers());
        if (m.delivery.simNoRecipient) sim.person(m.id, SimulatorLink.Person.ABSENT);
        engine.add(m);
        save(true);
        return m.id;
    }

    // ---------- 노선 좌석 ----------

    /** 예약을 받는 노선 서비스의 그날 운행편 */
    public synchronized List<SeatBook.Offer> seatOffers(String serviceId, LocalDate date) {
        title(serviceId);
        return seats.offers(serviceId, date);
    }

    public synchronized Reservation bookSeat(SeatBook.Ask q) {
        room();
        if (q.legs() != null) q.legs().stream().filter(l -> l != null && l.trip() != null && l.trip().contains("/" + DateTimeFormatter.BASIC_ISO_DATE.format(today()) + "-"))
                .map(l -> l.trip().substring(0, l.trip().lastIndexOf('/'))).distinct().forEach(this::running);
        Reservation v = seats.book(q);
        save(true);
        return v;
    }

    /** @param ride 취소할 운행편의 순서. null이면 남은 것 모두 */
    public synchronized void cancelSeat(Reservation v, Integer ride) {
        seats.cancel(v, ride);
        save(true);
    }

    /** @param trip 옮길 운행편. null이면 바뀐 시각 그대로 탄다 */
    public synchronized void modifySeat(Reservation v, int ride, String trip) {
        seats.modify(v, ride, trip);
        save(true);
    }

    /** 승객이 차량의 인증 단말에 승차 번호를 넣었다. */
    public synchronized SeatBook.Check presentSeat(String agentId, String code) {
        SeatBook.Check c = seats.present(agentId, code);
        save(true);
        return c;
    }

    public synchronized int randomSeats(String serviceId, int n) {
        virtualOnly();
        title(serviceId);
        int made = seats.random(serviceId, Math.clamp(n, 1, 100));
        save(true);
        return made;
    }

    // ---------- 운행편 변경 ----------

    /** 임시편을 낸다. 그 무렵의 운행편에서 자리를 기다리던 승객에게 좌석을 먼저 준다. */
    public synchronized void addRun(String serviceId, LocalTime time, String agentId) {
        String title = title(serviceId);
        running(serviceId);
        if (time == null) throw new IllegalArgumentException("출발 시각을 넣어 주세요");
        Instant at = today().atTime(time).atZone(RouteMissionPlanner.KST).toInstant();
        if (!at.isAfter(now)) throw new IllegalArgumentException("지금보다 뒤의 시각을 넣어 주세요");
        int seq = extras() + 1;
        Mission m = spare(serviceId, at, agentId, serviceId + "/" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(today().atTime(time)) + "+" + seq, time + " 임시편", seq);
        engine.add(m);
        events.add("runAdded", EventLog.Level.INFO, m.id, null, agentId, title + ": " + time + " 임시편을 추가함 (" + agentId + ")");
        seats.opened(m.trips.getFirst().key);
        save(true);
    }

    /** 아직 떠나지 않은 운행편의 차량을 바꾼다. 운행편 식별자는 그대로다. */
    public synchronized void replaceVehicle(String key, String agentId) {
        MissionEngine.RunStatus s = key == null ? null : engine.run(key);
        if (s == null || s.trip().state != Mission.TripState.PLANNED) throw new IllegalArgumentException("아직 떠나지 않은 운행편만 차량을 바꿀 수 있습니다");
        if (agentId != null && agentId.equals(s.trip().agentId)) throw new IllegalArgumentException("이미 이 차량이 맡고 있습니다");
        Mission m = spare(s.mission().serviceId, s.trip().departure, agentId, key, s.trip().label(), extras() + 1);
        m.trips.getFirst().visits = s.trip().visits;
        m.trips.getFirst().capacity = Math.min(s.trip().capacity, fleet.agent(agentId).passengerCapacity());
        engine.handOver(key);
        engine.add(m);
        events.add("vehicleReplaced", EventLog.Level.INFO, m.id, null, agentId, s.trip().label() + "의 차량을 " + (s.trip().agentId == null ? "" : s.trip().agentId + "에서 ") + agentId + "로 바꿈");
        save(true);
    }

    private int extras() {
        return (int) engine.missions().stream().filter(m -> m.extra).count();
    }

    private Mission spare(String serviceId, Instant at, String agentId, String key, String name, int seq) {
        if (config == null || agentId == null || !config.agents().containsKey(agentId)) throw new IllegalArgumentException("투입할 차량을 골라 주세요");
        Mission m = planner.extra(config, serviceId, at, agentId, key, name, run, seq);
        String why = engine.unable(m, agentId);
        if (why != null) throw new IllegalArgumentException(agentId + "를 투입할 수 없습니다: " + why);
        return m;
    }

    public synchronized void cancelRun(String key, String reason) {
        engine.cancelRun(key, reason == null || reason.isBlank() ? "관제 관리자가 결행함" : reason.strip());
        save(true);
    }

    /** 이 차량을 다음 출발 시각에 떠나보내지 않는다. */
    public synchronized void holdDeparture(String agentId, String reason) {
        engine.holdDeparture(agentId, reason);
        save(true);
    }

    /** 가상 차량의 문에 무언가 걸리게 하거나 치운다. */
    public synchronized void jam(String agentId, boolean on) {
        virtualOnly();
        sim.jam(agentId, on);
        events.add(on ? "simJam" : "simClear", EventLog.Level.INFO, null, null, agentId, agentId + (on ? " 문에 물건이 걸림 (시뮬레이션)" : " 문에 걸린 것을 치움 (시뮬레이션)"));
        save(true);
    }

    /** 이 차량이 지금 하는 운행편. 없으면 null. read 안에서만 읽는다 */
    public MissionEngine.RunStatus currentRun(String agentId) {
        return engine.currentRun(agentId);
    }

    /** 좌석 원장. read 안에서만 읽는다 */
    public SeatBook seats() {
        return seats;
    }

    // ---------- 가맹점 주문 ----------

    /** 주문을 받는 가맹점. token: 가맹점 화면의 열쇠. ad: 노선 승객에게 보일 상품 소개, 없으면 null */
    public record Shop(String serviceId, String id, String name, double x, double y, int cookMin, String token, String ad) {}

    private List<Shop> shops(ConfigSnapshot c) {
        List<Shop> out = new ArrayList<>();
        c.services().forEach((id, s) -> Docs.maps(Docs.map(s, "robotDelivery"), "stores").forEach(x -> out.add(new Shop(id, Docs.str(x, "id"), Docs.str(x, "name"),
                Docs.num(Docs.get(x, "location", "x")), Docs.num(Docs.get(x, "location", "y")), x.get("cookMin") instanceof Number n ? n.intValue() : 15,
                store.storeKey(id, Docs.str(x, "id"), Mission.newToken()), store.storeAd(id, Docs.str(x, "id"))))));
        return List.copyOf(out);
    }

    public List<Shop> shops() {
        return shops;
    }

    /** 가맹점에 주문한다. 가맹점이 받아들여야 로봇을 보낸다. */
    public synchronized String order(DeliveryPlanner.Order q) {
        accepting(q.serviceId());
        save(true);
        Mission m = deliveries.plan(config, q, now, run, store.requests(run, "delivery") + 1, engine.lockers());
        engine.add(m);
        save(true);
        return m.id;
    }

    /** 가맹점이 노선 승객에게 보일 상품 소개를 올린다. 비우면 내린다. */
    public synchronized void advertise(Shop s, String text) {
        String ad = text == null || text.isBlank() ? null : text.strip();
        if (ad != null && ad.length() > 60) throw new IllegalArgumentException("상품 소개는 60자 안으로 적어 주세요");
        store.storeAd(s.serviceId(), s.id(), ad);
        shops = shops(config);
        events.add("adPosted", EventLog.Level.INFO, null, null, null, s.name() + (ad == null ? "이(가) 상품 소개를 내림" : "이(가) 상품 소개를 올림: " + ad));
        save(true);
    }

    /** 노선 승객에게 하는 연계 제안. ride: 예약 안에서 맞출 운행편의 순서 */
    public record Proposal(int ride, String service, String store, String name, String ad, String stop, LinkedOrders.Offer offer) {}

    /** 소개를 올린 가게마다, 이 예약의 돌아오는 운행편에서 내릴 때에 맞춰 받을 수 있는지 따진다. 돌아오는 운행편이 없으면 비어 있다. */
    public synchronized List<Proposal> proposals(Reservation v) {
        int no = config == null ? -1 : seats.homeward(v);
        if (no < 0) return List.of();
        Reservation.Ride r = v.rides.get(no);
        return shops.stream().filter(s -> s.ad() != null).map(s -> new Proposal(no, s.serviceId(), s.id(), s.name(), s.ad(), r.toName, propose(s, r))).toList();
    }

    private LinkedOrders.Offer propose(Shop s, Reservation.Ride r) {
        if (stops.containsKey(s.serviceId()) || unlinked(s.serviceId())) return new LinkedOrders.Offer(null, null, null, 0, "지금은 배달을 받지 않습니다");
        Map<String, Object> block = DeliveryPlanner.block(config.services().get(s.serviceId()));
        String size = java.util.stream.Stream.of("S", "M", "L").filter(ConfigSnapshot.strings(block.get("sizes"))::contains).findFirst().orElseThrow();
        return LinkedOrders.offer(config, travel, s.serviceId(), s.x(), s.y(), s.cookMin(), size, DeliveryPlanner.temperatures(block).getFirst(), r, seats.eta(r.trip, r.to, r.alightAt), engine.lockers(), now);
    }

    /** 제안대로 주문한다. 그사이에 받을 수 없게 되었으면 거절한다. */
    public synchronized String orderHomeward(Reservation v, String serviceId, String storeId, String items) {
        Proposal p = proposals(v).stream().filter(x -> x.service().equals(serviceId) && x.store().equals(storeId)).findFirst().orElseThrow(() -> new IllegalArgumentException("지금은 이 가게에 맞춰 주문할 수 없습니다"));
        if (p.offer().why() != null) throw new IllegalArgumentException(p.offer().why());
        String id = order(new DeliveryPlanner.Order(serviceId, storeId, items, null, null, false, p.offer().locker(), LinkedOrders.readyBy(p.offer())));
        String token = delivery(id).delivery.token;
        seats.ordered(v, v.rides.get(p.ride()), token, p.name() + "에 주문했습니다. 가게가 받으면 " + p.stop() + " 옆 " + p.offer().lockerName() + "에서 " + p.offer().at().atZone(RouteMissionPlanner.KST).format(DateTimeFormatter.ofPattern("HH:mm")) + "에 받으실 수 있습니다. 운행이 늦어져도 보관함에서 기다립니다");
        save(true);
        return token;
    }

    private DeliveryPlanner.Order beside(Mission m, String storeId, String items, boolean simAccepts) {
        return new DeliveryPlanner.Order(m.serviceId, storeId, items, new DeliveryPlanner.Point(m.delivery.destX, m.delivery.destY), m.delivery.handoverMethod, simAccepts, m.delivery.to == null ? null : m.delivery.to.locker);
    }

    private Mission delivery(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id) && m.delivery != null).findFirst().orElseThrow(() -> new IllegalArgumentException("없는 배달입니다"));
    }

    /** 다른 가게의 물품을 하던 배달에 함께 받을 때와 따로 받을 때의 도착 예상 */
    public synchronized MissionEngine.Quote quote(String id, String storeId) {
        return engine.quote(id, deliveries.storeOrder(config, beside(delivery(id), storeId, "-", false), now));
    }

    /**
     * 다른 가게에 더 주문한다.
     *
     * @param join 하던 배달에 함께 받는다. false면 새 배달로 받는다
     * @return 새 배달의 고객 화면 열쇠. 함께 받으면 null
     */
    public synchronized String orderMore(String id, String storeId, String items, boolean join) {
        Mission m = delivery(id);
        accepting(m.serviceId);
        DeliveryPlanner.Order q = beside(m, storeId, items, m.delivery.order != null && m.delivery.order.simAccepts);
        if (!join) return delivery(order(q)).delivery.token;
        engine.askJoin(id, deliveries.storeOrder(config, q, now));
        save(true);
        return null;
    }

    public synchronized void acceptOrder(String id, int no, Integer cookMin) {
        accept(id, no, cookMin);
        save(true);
    }

    /** 함께 받으려던 주문인데 로봇이 이미 닿았으면, 가맹점은 받아들였으므로 새 배달로 이어 간다. */
    private void accept(String id, int no, Integer cookMin) {
        if (engine.acceptOrder(id, no, cookMin)) return;
        Mission m = delivery(id);
        Mission.StoreOrder o = m.delivery.orders().get(no);
        save(true);
        Mission extra = deliveries.plan(config, beside(m, o.store, o.items, false), now, run, store.requests(run, "delivery") + 1, engine.lockers());
        engine.add(extra);
        engine.acceptOrder(extra.id, 0, o.cookMin);
        o.movedTo = extra.delivery.token;
        engine.moved(m, o, extra);
        save(true);
    }

    public synchronized void rejectOrder(String id, int no, String reason) {
        engine.rejectOrder(id, no, reason);
        save(true);
    }

    public synchronized void cancelJoined(String id, int no) {
        engine.cancelJoined(id, no);
        save(true);
    }

    public synchronized String randomOrder(String serviceId) {
        virtualOnly();
        return order(deliveries.random(config, serviceId));
    }

    // ---------- 연계 배송 ----------

    /** 연계 배송 요청을 받는다. 할 수 있는 환적 방식과 중계거점 가운데 가장 빨리 전달할 것을 고른다. */
    public synchronized String relay(RelayPlanner.Request q) {
        accepting(q.serviceId());
        save(true);
        RelayPlanner.Options options = relays.plan(config, q, now, run, store.requests(run, "relay") + 1, engine.lockers());
        List<Planner.Way> ways = new ArrayList<>();
        for (Mission m : options.missions()) {
            Map<String, String> why = new LinkedHashMap<>();
            Instant at = engine.tryRelay(m, why);
            if (at == null) options.reasons().add(RelayPlanner.METHOD.get(m.relay.method) + ": " + String.join(", ", why.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList()));
            else ways.add(new Planner.Way(m, at));
        }
        if (ways.isEmpty()) throw new Rejected("지금 이 요청을 나를 방법이 없습니다", ". " + String.join(" / ", options.reasons()));
        ways.sort(Comparator.comparing(Planner.Way::arrive));
        Mission best = Planner.ask(() -> choices.way(List.copyOf(ways)), ways).mission();
        if (best.delivery.simNoRecipient) sim.person(best.id, SimulatorLink.Person.ABSENT);
        engine.add(best);
        save(true);
        return best.id;
    }

    public synchronized String randomRelay(String serviceId) {
        virtualOnly();
        return relay(relays.random(config, serviceId));
    }

    // ---------- 차량 호출 ----------

    /** 이곳에서 걸어가 타거나 내릴 수 있는 승차점 추천. 걷는 길을 구하느라 오래 걸릴 수 있어 운행을 잠그지 않는다 */
    public List<CallPlanner.StopPoint> stopPoints(String serviceId, DeliveryPlanner.Point p) {
        return calls.recommend(read(this::config), serviceId, p);
    }

    /** 호출을 받아 임무로 만든다. 바로 부른 호출은 최대 대기 안에 갈 수 있는 차량이 있을 때만 받는다. */
    public synchronized String call(CallPlanner.Request q) {
        return call(q, false);
    }

    /** @param hold 지금 보낼 차량이 없으면 거절하지 말고 차량이 날 때까지 기다린다 */
    public String call(CallPlanner.Request q, boolean hold) {
        return call(q, hold, false);
    }

    /** @param guardian 승객이 정한 보호자에게 이 운행을 보여 준다 */
    public synchronized String call(CallPlanner.Request q, boolean hold, boolean guardian) {
        accepting(q.serviceId());
        save(true);
        Mission m = calls.plan(config, q, now, run, store.requests(run, "call") + 1);
        if (m.call.reservedAt == null) {
            Instant at = engine.earliestPickup(m);
            if (at == null || at.isAfter(m.call.latestPickup)) {
                if (!hold) throw new NoVehicle("지금은 " + Duration.between(now, m.call.latestPickup).toMinutes() + "분 안에 갈 수 있는 차량이 없습니다"
                        + (at == null ? "" : " (가장 빠른 차량이 약 " + Math.ceilDiv(Duration.between(now, at).toSeconds(), 60) + "분 뒤 도착)"));
                m.call.onHold = true;
                m.call.latestPickup = m.call.deadline = now.plus(HOLD);
            } else {
                CallPlanner.promise(m, at);
            }
        }
        if (guardian) m.call.guardianToken = Mission.newToken();
        if (m.call.simNoPassenger) sim.person(m.id, SimulatorLink.Person.ABSENT);
        engine.add(m);
        save(true);
        return m.id;
    }

    public synchronized String randomCall(String serviceId) {
        virtualOnly();
        return call(calls.random(config, serviceId));
    }

    // ---------- 운영자 개입 ----------

    public synchronized void hold(String id) {
        engine.hold(id);
        save(true);
    }

    public synchronized void prioritize(String id, int priority) {
        engine.prioritize(id, priority);
        save(true);
    }

    public synchronized void resume(String id) {
        engine.resume(id);
        save(true);
    }

    public synchronized void cancel(String id) {
        engine.cancel(id);
        save(true);
    }

    /** 고객이 자기 요청을 취소한다. 인계하는 중이면 끝난 뒤에 처리한다. */
    public synchronized void cancelByCustomer(String id) {
        engine.cancelByCustomer(id);
        save(true);
    }

    /** 사람을 기다리는 시간을 늘린다. */
    public synchronized void extendWait(String id) {
        engine.extendWait(id);
        save(true);
    }

    /** 고객이 차량이 기다리는 곳으로 가고 있다고 답한다. */
    public synchronized void comingByCustomer(String id, String contact) {
        engine.comingByCustomer(id, contact);
        save(true);
    }

    /**
     * 요청의 접점을 바꾼다.
     *
     * @param what   destination, pickup, via(호출만, 경유지를 더함)
     * @param locker 배송의 접점을 무인보관함으로 바꾸면 그 id
     */
    public synchronized void change(String id, String what, DeliveryPlanner.Point to, String locker, boolean operator) {
        engine.change(id, what, to, locker, operator);
        save(true);
    }

    public void change(String id, String what, DeliveryPlanner.Point to, boolean operator) {
        change(id, what, to, null, operator);
    }

    /** 노선 운행편에 실으려던 물품이 어디 있는지 확인한 운영자가 이어서 할 일을 정한다. */
    public synchronized void settleRide(String id, String where) {
        engine.settleRide(id, where);
        save(true);
    }

    /** 노선 운행편에 싣고 내리는 현장요원이 마쳤다고 알린다. */
    public synchronized void declareByStaff(String id) {
        engine.declareByStaff(id);
        save(true);
    }

    /** 현장을 확인한 운영자가 보관함에서 풀리지 않은 인계를 끝낸다. */
    public synchronized void settleLocker(String id) {
        engine.settleLocker(id);
        save(true);
    }

    /** 이 크기와 온도의 물품을 넣을 빈 칸이 있는 보관함. (x, y)에서 가까운 순서 */
    public synchronized List<Lockers.Offer> lockerOffers(String serviceId, String size, String temperature, double x, double y) {
        return config == null ? List.of() : Lockers.offers(config, serviceId, size, temperature, x, y, engine.lockers(), now);
    }

    /** 고객이 경유지에서 문을 열라고 한다. */
    public synchronized void openByCustomer(String id, String contact) {
        engine.openByCustomer(id, contact);
        save(true);
    }

    /** 고객이 화면에서 물품을 옮겼거나 타고 내렸다고 알린다. */
    public synchronized void declareByCustomer(String id, String contact) {
        engine.declareByCustomer(id, contact);
        save(true);
    }

    public synchronized void ack(long seq) {
        save(true); // 아직 저장하지 않은 경고일 수 있다
        events.ack(seq);
    }

    // ---------- 읽기 ----------

    /** 잠근 채로 읽는다. 돌려주는 값은 바뀌지 않는 사본이어야 한다. */
    public synchronized <T> T read(Supplier<T> f) {
        return f.get();
    }

    /** 장애나 보류로 멈춰 처분을 정할 운행편. 없으면 null */
    public MissionEngine.Stopped stopped(Incident i) {
        return engine.stopped(i);
    }

    /** 아직 끝나지 않은 장애와 이상 상황 */
    public List<Incident> incidents() {
        return engine.incidents().open();
    }

    /** 화면에 보일 도착 예상. 여러 사람이 같은 때의 상태를 보아도 한 번만 어림한다. read 안에서만 부른다. */
    public Instant eta(Mission m) {
        return etas.computeIfAbsent(m.id, id -> Optional.ofNullable(engine.eta(m))).orElse(null);
    }

    public Instant now() {
        return now;
    }

    public double speed() {
        return speed;
    }

    public boolean paused() {
        return paused;
    }

    public int run() {
        return run;
    }

    public ConfigSnapshot config() {
        return config;
    }

    public List<String> configErrors() {
        return configErrors;
    }

    /** 지금 쓰는 설정을 읽은 파일과 그 내용의 지문. 폴더의 파일과 견주어 아직 반영하지 않은 것을 찾는다 */
    public Map<String, String> appliedFiles() {
        return appliedFiles;
    }

    public Collection<Mission> missions() {
        return engine.missions();
    }

    /** 바뀐 것이 있거나 1초가 지났으면 임무, 이벤트, 차량, 시계를 한 트랜잭션으로 저장한다. */
    private void save(boolean force) {
        etas.clear();
        long ms = System.currentTimeMillis();
        if (!force && engine.dirty().isEmpty() && engine.incidents().dirty().isEmpty() && infra.dirty().isEmpty() && seats.dirty().isEmpty() && !events.dirty() && ms - savedAtMs < 1000) return;
        tx.executeWithoutResult(s -> {
            engine.dirty().forEach(store::save);
            engine.incidents().dirty().forEach(i -> store.save(run, i));
            infra.dirty().forEach(f -> store.save(run, f));
            seats.dirty().forEach(v -> store.save(run, v));
            events.flush();
            store.saveVehicles(fleet.states());
            store.save(new PlatformStore.Clock(run, now, speed, paused, time.real(), started));
        });
        engine.dirty().clear();
        engine.incidents().saved();
        infra.saved();
        seats.dirty().clear();
        events.flushed();
        savedAtMs = ms;
    }
}
