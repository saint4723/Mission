package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.ALERT;
import static io.github.saint4723.mobilityops.event.EventLog.Level.INFO;
import static io.github.saint4723.mobilityops.event.EventLog.Level.WARN;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.assign.Allocator;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.Order;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.RuleRun;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.Mission.Trip;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;

/**
 * 임무 실행 엔진. 임무와 태스크의 상태를 옮기고, 차량을 정해 주문을 보내고, 템플릿의 예외 규칙을 실행한다.
 * 한 스레드에서만 부른다(PlatformService가 잠근다).
 */
@Component
public class MissionEngine {
    /** 첫 회차 시각보다 얼마나 일찍 정류장에 도착하게 할지 */
    private static final Duration MARGIN = Duration.ofMinutes(5);
    /** 첫 회차 시각이 지나도 차량이 없을 때 그 자리를 포기하기까지 */
    private static final Duration GIVE_UP = Duration.ofMinutes(10);

    private final FleetRegistry fleet;
    private final Allocator allocator;
    private final VehicleLink link;
    private final EventLog events;
    private final double cruise;

    private final Map<String, Mission> missions = new LinkedHashMap<>();
    private final Set<Mission> dirty = new LinkedHashSet<>();
    private ConfigSnapshot config;
    private Instant now = Instant.EPOCH;
    private int homeSeq;

    public MissionEngine(FleetRegistry fleet, Allocator allocator, VehicleLink link, EventLog events, PlatformProperties props) {
        this.fleet = fleet;
        this.allocator = allocator;
        this.link = link;
        this.events = events;
        this.cruise = props.sim().cruiseFactor();
    }

    // ---------- 바깥에서 부르는 일 ----------

    public void configure(ConfigSnapshot c) {
        config = c;
    }

    public void clear() {
        missions.clear();
        dirty.clear();
    }

    public Collection<Mission> missions() {
        return missions.values();
    }

    public Set<Mission> dirty() {
        return dirty;
    }

    public boolean has(String missionId) {
        return missions.containsKey(missionId);
    }

    public void add(Mission m) {
        missions.put(m.id, m);
        event("missionCreated", INFO, m, null, null, "임무 접수: " + m.title + ", " + m.trips.size() + "회 운행, 차량 " + m.tasks.stream().mapToInt(t -> t.slot).distinct().count() + "대");
        if (m.warning != null) event("planWarning", WARN, m, null, null, m.title + ": " + m.warning);
        state(m, State.PLANNED);
    }

    /** 서버를 다시 켰을 때: 진행 중이던 주문을 하던 단계부터 다시 보낸다. */
    public void restore(List<Mission> list) {
        for (Mission m : list) {
            missions.put(m.id, m);
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) if (t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED) send(t);
        }
    }

    public boolean busy(String agentId) {
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) if (agentId.equals(t.agentId) && !t.state.isFinal()) return true;
        }
        return false;
    }

    public void hold(String id) {
        Mission m = active(id);
        if (m.held) return;
        m.held = true;
        event("operatorHold", WARN, m, null, null, "운영자가 임무를 보류함");
        List<Map<String, Object>> rule = m.exceptions.get("operatorRequest");
        // 규칙이 없어도 보류는 항상 안전 대기다
        if (rule == null || rule.stream().anyMatch(s -> "holdSafe".equals(s.get("do")))) agentsOf(m).forEach(a -> link.command(a, VehicleLink.Command.HOLD));
        derive(m);
    }

    public void resume(String id) {
        Mission m = active(id);
        if (!m.held) return;
        m.held = false;
        agentsOf(m).forEach(a -> link.command(a, VehicleLink.Command.RESUME));
        event("operatorResume", INFO, m, null, null, "운영자가 임무를 재개함");
        derive(m);
    }

    public void cancel(String id) {
        Mission m = active(id);
        Set<String> agents = agentsOf(m);
        m.held = false;
        m.rules.clear();
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        for (Trip t : m.trips) {
            if (t.state == TripState.PLANNED) t.state = TripState.CANCELLED;
            if (t.state == TripState.RUNNING) t.state = TripState.INTERRUPTED;
        }
        event("operatorCancel", WARN, m, null, null, "운영자가 임무를 취소함");
        state(m, State.CANCELLED);
        for (String a : agents) {
            link.command(a, VehicleLink.Command.CANCEL_ORDER);
            VehicleState s = fleet.state(a);
            if (s != null && !s.faulted()) sendHome(a);
        }
    }

    /** 고친 차량: 맡은 일이 있으면 하던 단계부터 잇고, 없으면 거점으로 보낸다. */
    public void repaired(String agentId) {
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) {
                if (!agentId.equals(t.agentId) || t.state.isFinal()) continue;
                m.rules.removeIf(r -> "agentFailure".equals(r.event) && agentId.equals(r.agentId));
                event("agentRecovered", INFO, m, t, agentId, agentId + "가 하던 일을 이어서 함");
                if (m.held) link.command(agentId, VehicleLink.Command.HOLD);
                derive(m);
                dirty.add(m);
                return;
            }
        }
        sendHome(agentId);
    }

    /** 아직 차량을 정하지 않은 임무를 거둬들인다. 새 설정으로 다시 만들기 위해서다. */
    public void withdrawPlanned() {
        for (Mission m : List.copyOf(missions.values())) {
            if (m.state != State.PLANNED) continue;
            for (Task t : m.tasks) finish(t, TaskState.FAILED);
            m.trips.forEach(t -> t.state = TripState.CANCELLED);
            m.withdrawn = true;
            event("missionWithdrawn", INFO, m, null, null, "새 설정으로 다시 계획하기 위해 거둬들임");
            m.state = State.CANCELLED;
            dirty.add(m);
            missions.remove(m.id);
        }
    }

    /** 임무 없이 거점으로 보낸다. 가는 길에 새 임무를 받으면 그 임무를 먼저 한다. */
    public void sendHome(String agentId) {
        Agent a = fleet.agent(agentId);
        if (a == null || busy(agentId)) return;
        link.send(new Order("home-" + agentId + "-" + now.getEpochSecond() + "-" + ++homeSeq, agentId, List.of(Step.home(null).at(a.homeX(), a.homeY())), 0));
        events.add("returnHome", INFO, null, null, agentId, agentId + " 거점으로 복귀");
    }

    // ---------- 한 번의 처리 ----------

    public void tick(Instant t) {
        now = t;
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            progress(m);
            faults(m);
            for (RuleRun r : List.copyOf(m.rules)) if (r.reassignUntil != null) retryReassign(m, r);
            if (!m.held) {
                assign(m);
                risk(m);
            }
            derive(m);
        }
    }

    /** 차량 보고로 태스크와 회차를 진행시킨다. */
    private void progress(Mission m) {
        for (Task t : m.tasks) {
            if (t.state != TaskState.RUNNING && t.state != TaskState.ASSIGNED) continue;
            VehicleState s = fleet.state(t.agentId);
            if (s == null || !t.orderId.equals(s.orderId())) continue;
            if (t.state == TaskState.ASSIGNED) {
                t.state = TaskState.RUNNING;
                t.startedAt = now;
                dirty.add(m);
                event("taskRunning", INFO, m, t, t.agentId, t.agentId + " " + t.title + " 시작");
            }
            while (t.progress < s.stepIndex()) {
                stepDone(m, t, t.steps.get(t.progress));
                t.progress++;
                dirty.add(m);
            }
            if (t.progress >= t.steps.size()) {
                finish(t, TaskState.COMPLETED);
                event("taskCompleted", INFO, m, t, t.agentId, t.agentId + " " + t.title + " 완료");
            }
        }
    }

    private void stepDone(Mission m, Task t, Step s) {
        if (s.mark() == null) return;
        Trip trip = m.trip(s.trip());
        if (s.mark() == Step.Mark.DEPART) {
            trip.state = TripState.RUNNING;
            trip.actualDeparture = now;
            trip.agentId = t.agentId;
            long late = Duration.between(trip.departure, now).toSeconds();
            event("tripDeparted", late > m.toleranceSec ? WARN : INFO, m, t, t.agentId,
                    (trip.index + 1) + "회차 출발 (" + t.agentId + (late >= 60 ? ", " + late / 60 + "분 늦음)" : ")"));
        } else {
            trip.state = TripState.COMPLETED;
            event("tripCompleted", INFO, m, t, t.agentId, (trip.index + 1) + "회차 완료 (" + t.agentId + ")");
        }
    }

    private void faults(Mission m) {
        Set<Integer> seen = new HashSet<>();
        for (Task t : m.tasks) {
            if (t.state.isFinal() || t.agentId == null || !seen.add(t.slot)) continue;
            VehicleState s = fleet.state(t.agentId);
            if (s == null || !s.faulted() || m.rules.stream().anyMatch(r -> t.id.equals(r.taskId) && "agentFailure".equals(r.event))) continue;
            event("agentFailure", WARN, m, t, t.agentId, t.agentId + " 고장 (" + t.title + " 중)");
            exception(m, "agentFailure", t);
        }
    }

    private void assign(Mission m) {
        for (Task t : m.tasks) {
            if (t.state != TaskState.WAITING || !t.after.stream().allMatch(a -> m.task(a).state == TaskState.COMPLETED)) continue;
            if (t.agentId != null) { // 앞 태스크와 같은 차량
                if (!fleet.state(t.agentId).faulted()) start(m, t);
                continue;
            }
            Trip first = m.trips.stream().filter(x -> x.slot == t.slot && x.state == TripState.PLANNED).findFirst().orElse(null);
            if (first == null) {
                killSlot(m, t.slot);
                continue;
            }
            Step target = t.steps.stream().filter(s -> s.type() == Step.Type.MOVE && !s.home()).findFirst().orElse(null);
            double x = target == null ? 0 : target.x(), y = target == null ? 0 : target.y();
            var c = fleet.candidates(m.allowedAgents, need(m, t), this::busy);
            List<Allocator.Candidate> list = c.agents().stream().map(a -> new Allocator.Candidate(a, fleet.state(a.id()))).toList();
            Optional<Agent> pick = list.isEmpty() ? Optional.empty() : allocator.choose(new Allocator.Request(m.id, t.id, x, y), list);
            if (pick.isPresent()) {
                VehicleState s = fleet.state(pick.get().id());
                Instant arrive = Travel.finish(now, s.x(), s.y(), withHome(t.steps, pick.get()), 0, t.steps.size(), pick.get().maxSpeedKph(), cruise);
                if (arrive.plus(MARGIN).isBefore(first.departure)) continue; // 아직 떠날 때가 아니다
                give(m, t, pick.get());
                start(m, t);
            } else if (!now.isBefore(first.departure.minus(MARGIN)) && !t.waitingReported) {
                t.waitingReported = true;
                dirty.add(m);
                event("noCandidate", ALERT, m, t, null, (t.slot + 1) + "번 차량 자리에 맞는 차량이 없음: " + c.rejected());
            } else if (now.isAfter(first.departure.plus(GIVE_UP))) {
                killSlot(m, t.slot);
                spread(m, t.slot);
            }
        }
    }

    private FleetRegistry.Need need(Mission m, Task t) {
        // 같은 차량이 이어서 할 태스크의 조건도 함께 본다
        Set<String> caps = new LinkedHashSet<>(t.requires);
        Integer battery = t.minBatteryPct, seats = t.minPassengerCapacity;
        for (Task o : m.slot(t.slot)) {
            if (o == t || o.state.isFinal()) continue;
            caps.addAll(o.requires);
            if (o.minPassengerCapacity != null) seats = seats == null ? o.minPassengerCapacity : Integer.valueOf(Math.max(seats, o.minPassengerCapacity));
        }
        return new FleetRegistry.Need(caps, t.zone, battery, seats, m.serviceOdd);
    }

    /** 태스크와, 같은 차량이 이어서 할 태스크에 차량을 정한다. */
    private void give(Mission m, Task t, Agent a) {
        for (Task o : m.slot(t.slot)) {
            if (o.state.isFinal() || (o != t && o.sameAgentAs == null)) continue;
            o.agentId = a.id();
            o.steps = new ArrayList<>(withHome(o.steps, a));
        }
        for (Trip x : m.trips) if (x.slot == t.slot && x.state == TripState.PLANNED) x.agentId = a.id();
        dirty.add(m);
    }

    private static List<Step> withHome(List<Step> steps, Agent a) {
        return steps.stream().map(s -> s.home() ? s.at(a.homeX(), a.homeY()) : s).toList();
    }

    private void start(Mission m, Task t) {
        t.state = TaskState.ASSIGNED;
        dirty.add(m);
        event("taskAssigned", INFO, m, t, t.agentId, t.title + "에 " + t.agentId + " 할당");
        newOrder(t);
    }

    private void newOrder(Task t) {
        t.orderSeq++;
        send(t);
    }

    private void send(Task t) {
        Mission m = missions.values().stream().filter(x -> x.tasks.contains(t)).findFirst().orElseThrow();
        t.orderId = m.id + "/" + t.id + "/" + t.orderSeq;
        link.send(new Order(t.orderId, t.agentId, List.copyOf(t.steps), t.progress));
    }

    /** 다음 출발 시각에 늦을 것 같으면 회차마다 한 번 예외 규칙을 실행한다. */
    private void risk(Mission m) {
        for (Task t : m.tasks) {
            if (t.state != TaskState.RUNNING) continue;
            VehicleState s = fleet.state(t.agentId);
            if (s == null || s.faulted()) continue;
            int until = -1;
            for (int i = t.progress; i < t.steps.size(); i++) {
                if (t.steps.get(i).type() == Step.Type.WAIT_UNTIL) {
                    until = i;
                    break;
                }
            }
            if (until < 0) continue;
            Trip trip = m.trip(t.steps.get(until).trip());
            if (trip.riskNotified) continue;
            Instant eta = Travel.finish(now, s.x(), s.y(), t.steps, t.progress, until, fleet.agent(t.agentId).maxSpeedKph(), cruise);
            long late = Duration.between(trip.departure, eta).toSeconds();
            if (late <= m.toleranceSec) continue;
            trip.riskNotified = true;
            dirty.add(m);
            event("deadlineRisk", WARN, m, t, t.agentId, (trip.index + 1) + "회차가 약 " + Math.round(late / 60.0) + "분 늦을 것으로 예상");
            exception(m, "deadlineRisk", t);
        }
    }

    // ---------- 예외 규칙 ----------

    private void exception(Mission m, String name, Task t) {
        RuleRun r = new RuleRun();
        r.event = name;
        r.taskId = t.id;
        r.agentId = t.agentId;
        m.rules.add(r);
        dirty.add(m);
        if (!m.exceptions.containsKey(name)) { // 규칙이 없으면 보류하고 운영자에게 넘긴다
            hold(m.id);
            event("escalated", ALERT, m, t, t.agentId, "예외 규칙이 없어 임무를 보류함. 운영자 확인 필요");
            if (!"agentFailure".equals(name)) m.rules.remove(r);
            return;
        }
        runRules(m, r);
    }

    private void runRules(Mission m, RuleRun r) {
        List<Map<String, Object>> steps = m.exceptions.get(r.event);
        while (r.next < steps.size()) {
            Map<String, Object> s = steps.get(r.next);
            if ("previousFailed".equals(s.get("when")) && !r.previousFailed) {
                r.next++;
                continue;
            }
            Map<String, Object> params = params(s);
            Task t = m.task(r.taskId);
            String target = String.valueOf(s.get("target"));
            boolean ok = true;
            switch (String.valueOf(s.get("do"))) {
                case "holdSafe" -> {
                    link.command(r.agentId, VehicleLink.Command.HOLD);
                    event("holdSafe", INFO, m, t, r.agentId, r.agentId + " 안전 정지");
                }
                case "notify" -> notifyTarget(m, r, t, target, params);
                case "escalate" -> event("escalated", ALERT, m, t, r.agentId, r.agentId + " 문제를 자동으로 해결하지 못함. 운영자 확인 필요");
                case "resume" -> link.command(r.agentId, VehicleLink.Command.RESUME);
                case "cancel" -> {
                    cancel(m.id);
                    return;
                }
                case "reassign" -> {
                    if (!canReassign(m, t)) {
                        killSlot(m, t.slot);
                        ok = false;
                        break;
                    }
                    int min = params.get("timeoutMin") instanceof Number n ? n.intValue() : 10;
                    r.reassignUntil = now.plus(Duration.ofMinutes(min));
                    event("reassigning", INFO, m, t, r.agentId, r.agentId + "를 대신할 차량을 찾는 중 (최대 " + min + "분)");
                    dirty.add(m);
                    retryReassign(m, r);
                    return;
                }
                case "replan" -> {
                    if ("remainingTrips".equals(params.get("scope"))) spread(m, t.slot);
                    else ok = unsupported(m, t, s);
                }
                default -> ok = unsupported(m, t, s);
            }
            r.previousFailed = !ok;
            r.next++;
        }
        m.rules.remove(r);
        dirty.add(m);
        // 규칙을 다 실행했는데도 고장 난 차량이 그대로 맡고 있으면 그 자리를 포기한다
        Task t = m.task(r.taskId);
        if ("agentFailure".equals(r.event) && !t.state.isFinal() && r.agentId.equals(t.agentId)) {
            killSlot(m, t.slot);
            spread(m, t.slot);
        }
    }

    private boolean unsupported(Mission m, Task t, Map<String, Object> s) {
        event("ruleSkipped", WARN, m, t, null, "아직 지원하지 않는 예외 규칙 단계: " + s.get("do"));
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> params(Map<String, Object> s) {
        return s.get("params") instanceof Map<?, ?> p ? (Map<String, Object>) p : Map.of();
    }

    private void notifyTarget(Mission m, RuleRun r, Task t, String target, Map<String, Object> params) {
        String who = switch (target) {
            case "passengers" -> "승객";
            case "operator" -> "운영자";
            case "customer" -> "고객";
            default -> target;
        };
        String what = "vehicleFault".equals(params.get("message")) ? r.agentId + " 고장으로 운행이 지연됨" : "agentFailure".equals(r.event) ? r.agentId + " 고장" : "운행 지연 예상";
        event("notice", INFO, m, t, r.agentId, who + " 알림: " + what);
    }

    /** 남은 회차가 있어야 대신할 차량이 의미가 있다 (차고지로 돌아가는 길이면 회수만 하면 된다). */
    private static boolean canReassign(Mission m, Task t) {
        return !t.state.isFinal() && m.trips.stream().anyMatch(x -> x.slot == t.slot && (x.state == TripState.PLANNED || x.state == TripState.RUNNING));
    }

    private void retryReassign(Mission m, RuleRun r) {
        Task t = m.task(r.taskId);
        if (t.state.isFinal()) { // 다른 처리로 이미 끝남
            r.reassignUntil = null;
            m.rules.remove(r);
            dirty.add(m);
            return;
        }
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        Set<String> elsewhere = config.assignedElsewhere(m.serviceId, local.toLocalDate(), LocalTime.from(local));
        List<String> ids = fleet.agents().stream().map(Agent::id).filter(id -> !elsewhere.contains(id)).toList();
        int from = resumeIndex(t);
        Step next = t.steps.get(from);
        var c = fleet.candidates(ids, need(m, t), this::busy);
        Optional<Agent> pick = c.agents().isEmpty() ? Optional.empty()
                : allocator.choose(new Allocator.Request(m.id, t.id, next.home() ? 0 : next.x(), next.home() ? 0 : next.y()),
                        c.agents().stream().map(a -> new Allocator.Candidate(a, fleet.state(a.id()))).toList());
        if (pick.isPresent() && !m.held) {
            link.command(r.agentId, VehicleLink.Command.CANCEL_ORDER);
            // 마지막 정류장에서 멈춰 건너뛰는 단계에 회차의 끝이 있으면 그 회차는 마친 것으로 본다
            for (int i = t.progress; i < from; i++) if (t.steps.get(i).mark() == Step.Mark.TRIP_END) stepDone(m, t, t.steps.get(i));
            t.progress = from;
            give(m, t, pick.get());
            for (Trip x : m.trips) if (x.slot == t.slot && x.state == TripState.RUNNING) x.agentId = pick.get().id();
            event("reassigned", INFO, m, t, pick.get().id(), pick.get().id() + "가 " + r.agentId + "를 대신해 " + (next.label() == null ? "" : next.label() + "부터 ") + "이어서 운행");
            t.state = TaskState.ASSIGNED;
            newOrder(t);
            r.previousFailed = false;
        } else if (!now.isBefore(r.reassignUntil)) {
            event("reassignFailed", WARN, m, t, r.agentId, r.agentId + "를 대신할 차량이 없음: " + c.rejected());
            killSlot(m, t.slot);
            r.previousFailed = true;
        } else {
            return;
        }
        r.reassignUntil = null;
        r.next++;
        runRules(m, r);
    }

    /** 대체 차량이 시작할 단계: 하던 단계 다음의 정류장. 정류장이 없는 태스크(회송)는 처음부터. */
    private static int resumeIndex(Task t) {
        for (int i = t.progress; i < t.steps.size(); i++) {
            Step s = t.steps.get(i);
            if (s.type() == Step.Type.MOVE && s.stopId() != null) {
                // 정류장에서 멈췄고 아직 출발하지 않은 회차면 그 정류장부터 다시 한다
                Step cur = t.steps.get(t.progress);
                if (cur.trip() != null && !departed(t, cur.trip())) return firstOf(t, cur.trip());
                return i;
            }
        }
        for (int i = 0; i < t.steps.size(); i++) if (t.steps.get(i).trip() == null) return i;
        return t.progress;
    }

    private static boolean departed(Task t, int trip) {
        for (int i = 0; i < t.progress; i++) {
            Step s = t.steps.get(i);
            if (s.mark() == Step.Mark.DEPART && s.trip() == trip) return true;
        }
        return false;
    }

    private static int firstOf(Task t, int trip) {
        for (int i = 0; i < t.steps.size(); i++) if (t.steps.get(i).trip() != null && t.steps.get(i).trip() == trip) return i;
        throw new IllegalStateException("회차 단계가 없음: " + trip);
    }

    /** 차량 자리를 포기한다. 운행 중이던 회차는 중단으로 남고, 아직 떠나지 않은 회차는 spread가 다른 차량에 나눈다. */
    private void killSlot(Mission m, int slot) {
        for (Task t : m.slot(slot)) {
            if (t.state.isFinal()) continue;
            if (t.agentId != null) link.command(t.agentId, VehicleLink.Command.CANCEL_ORDER);
            finish(t, TaskState.FAILED);
            event("taskFailed", WARN, m, t, t.agentId, t.title + " 실패");
        }
        for (Trip x : m.trips) if (x.slot == slot && x.state == TripState.RUNNING) x.state = TripState.INTERRUPTED;
        dirty.add(m);
    }

    /** 포기한 자리의 남은 회차를 다른 차량에 나눈다. 살아 있는 자리면 할 일이 없다. */
    private void spread(Mission m, int slot) {
        if (m.slot(slot).stream().anyMatch(t -> !t.state.isFinal())) return;
        List<Trip> left = m.trips.stream().filter(x -> x.slot == slot && x.state == TripState.PLANNED).toList();
        if (left.isEmpty()) return;
        Map<Integer, List<Step>> blocks = new LinkedHashMap<>();
        for (Task t : m.slot(slot)) for (Step s : t.steps) if (s.trip() != null) blocks.computeIfAbsent(s.trip(), k -> new ArrayList<>()).add(s);
        List<Task> live = m.tasks.stream().filter(t -> t.slot != slot && !t.state.isFinal() && t.steps.stream().anyMatch(s -> s.trip() != null)).toList();
        if (live.isEmpty()) {
            left.forEach(x -> x.state = TripState.CANCELLED);
            event("tripsCancelled", ALERT, m, null, null, "운행할 차량이 없어 남은 " + left.size() + "개 회차를 취소함");
            dirty.add(m);
            return;
        }
        Set<Task> changed = new LinkedHashSet<>();
        for (Trip x : left) {
            Task to = live.stream().min(Comparator.comparingLong((Task t) -> m.trips.stream().filter(y -> y.slot == t.slot && y.state == TripState.PLANNED).count())
                    .thenComparing(t -> t.id)).orElseThrow();
            x.slot = to.slot;
            x.agentId = to.agentId;
            insert(m, to, blocks.get(x.index));
            changed.add(to);
        }
        event("tripsMoved", INFO, m, null, null, "남은 회차 " + left.stream().map(x -> String.valueOf(x.index + 1)).toList() + "를 다른 차량이 맡음");
        for (Task t : changed) if (t.state != TaskState.WAITING) newOrder(t);
        dirty.add(m);
    }

    /** 회차 묶음을 아직 떠나지 않은 회차들 사이에 출발 순서대로 끼운다. */
    private static void insert(Mission m, Task t, List<Step> block) {
        Map<Integer, List<Step>> todo = new LinkedHashMap<>();
        List<Step> keep = new ArrayList<>(t.steps.subList(0, t.progress));
        for (int i = 0; i < t.steps.size(); i++) {
            Step s = t.steps.get(i);
            if (s.trip() != null && m.trip(s.trip()).state == TripState.PLANNED) todo.computeIfAbsent(s.trip(), k -> new ArrayList<>()).add(s);
            else if (i >= t.progress) keep.add(s);
        }
        todo.put(block.getFirst().trip(), block);
        todo.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> keep.addAll(e.getValue()));
        t.steps = keep;
    }

    // ---------- 상태 ----------

    private void finish(Task t, TaskState s) {
        t.state = s;
        t.endedAt = now;
    }

    /** 임무 상태는 태스크 상태에서 정해진다. */
    private void derive(Mission m) {
        if (m.state.isFinal()) return;
        boolean done = m.tasks.stream().allMatch(t -> t.state.isFinal());
        if (done && m.rules.isEmpty()) {
            boolean any = m.trips.stream().anyMatch(t -> t.state == TripState.COMPLETED);
            state(m, any ? State.COMPLETED : State.FAILED);
        } else if (m.held) {
            state(m, State.SUSPENDED);
        } else if (m.rules.stream().anyMatch(r -> r.reassignUntil != null)) {
            state(m, State.REPLANNING);
        } else if (m.tasks.stream().anyMatch(t -> t.state != TaskState.WAITING)) {
            state(m, State.RUNNING);
        }
    }

    private void state(Mission m, State s) {
        if (m.state == s) return;
        m.state = s;
        dirty.add(m);
        long done = m.trips.stream().filter(t -> t.state == TripState.COMPLETED).count();
        String label = switch (s) {
            case CREATED -> "접수";
            case PLANNED -> "계획됨";
            case RUNNING -> "실행 중";
            case SUSPENDED -> "보류";
            case REPLANNING -> "재계획 중";
            case COMPLETED -> "완료 (" + m.trips.size() + "회 중 " + done + "회 운행)";
            case FAILED -> "실패";
            case CANCELLED -> "취소";
        };
        event("missionState", s == State.FAILED ? ALERT : INFO, m, null, null, m.title + ": " + label);
    }

    private Mission active(String id) {
        Mission m = missions.get(id);
        if (m == null) throw new IllegalArgumentException("없는 임무: " + id);
        if (m.state.isFinal()) throw new IllegalArgumentException("이미 끝난 임무입니다");
        return m;
    }

    private static Set<String> agentsOf(Mission m) {
        Set<String> out = new LinkedHashSet<>();
        for (Task t : m.tasks) if (t.agentId != null && !t.state.isFinal()) out.add(t.agentId);
        return out;
    }

    private void event(String type, EventLog.Level level, Mission m, Task t, String agent, String msg) {
        events.add(type, level, m.id, t == null ? null : t.id, agent, msg);
    }
}
