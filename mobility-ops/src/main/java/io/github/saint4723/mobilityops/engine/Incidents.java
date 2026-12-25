package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.ALERT;
import static io.github.saint4723.mobilityops.event.EventLog.Level.INFO;
import static io.github.saint4723.mobilityops.event.EventLog.Level.WARN;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.road.RoadNetwork.Route;

/**
 * 장애와 이상 상황의 처리: 관제 경고, 원격 정지와 진단, 원격 재기동, 현장 출동, 조치 결과.
 * 하던 임무를 어떻게 할지는 MissionEngine이 한다.
 */
public final class Incidents {
    /** 소식이 끊긴 것, 가지 못하고 서 있는 것, 길을 벗어난 것을 이상 상황으로 보는 기준 */
    private static final Duration SILENT = Duration.ofSeconds(30), BLOCKED = Duration.ofMinutes(3);
    /** 출발 보류가 이만큼 이어지면 어떻게 할지 정해 달라고 한다 */
    private static final Duration LONG_HOLD = Duration.ofMinutes(5);
    private static final double OFF_ROUTE_M = 100;

    private record Leg(String orderId, int step, Route route) {}

    private final MissionEngine engine;
    private final FleetRegistry fleet;
    private final VehicleLink link;
    private final EventLog events;
    private final Travel travel;
    private final Map<Integer, Incident> all = new LinkedHashMap<>();
    private final Set<Incident> dirty = new HashSet<>();
    private final Map<String, Instant> stuckSince = new HashMap<>();
    private final Map<String, Leg> legs = new HashMap<>();
    private int last;
    private Instant now;

    Incidents(MissionEngine engine, FleetRegistry fleet, VehicleLink link, EventLog events, Travel travel) {
        this.engine = engine;
        this.fleet = fleet;
        this.link = link;
        this.events = events;
        this.travel = travel;
    }

    void clear() {
        all.clear();
        dirty.clear();
        stuckSince.clear();
        legs.clear();
        last = 0;
    }

    /** @param no 이번 실행에서 마지막으로 쓴 번호 */
    public void restore(List<Incident> open, int no) {
        open.forEach(i -> all.put(i.no, i));
        last = no;
    }

    public List<Incident> open() {
        return all.values().stream().filter(i -> !i.isClosed()).toList();
    }

    public Set<Incident> dirty() {
        return dirty;
    }

    /** 저장한 뒤에 끝난 것을 내려놓는다. DB에는 남는다 */
    public void saved() {
        dirty.clear();
        all.values().removeIf(Incident::isClosed);
    }

    Incident of(String agentId) {
        return all.values().stream().filter(i -> !i.isClosed() && i.agentId.equals(agentId)).findFirst().orElse(null);
    }

    public Incident byWorker(String token) {
        return all.values().stream().filter(i -> !i.isClosed() && token.equals(i.workerToken)).findFirst().orElse(null);
    }

    /** 관제가 붙들고 있어 새 일을 맡길 수 없는 차량인지 */
    boolean holds(String agentId) {
        Incident i = of(agentId);
        return i != null && (i.excluded || i.stopAskedAt != null || i.dispatchAskedAt != null || i.restartAskedAt != null);
    }

    /** 관제가 이 차량의 출발을 붙들고 있는지 */
    boolean ordered(String agentId) {
        Incident i = of(agentId);
        return i != null && i.type.equals("orderHold") && !i.recovered;
    }

    /** 이 임무의 화물을 현장에서 꺼내기로 했는지 */
    boolean collecting(String missionId) {
        return open().stream().anyMatch(i -> missionId.equals(i.collecting));
    }

    // ---------- 감시 ----------

    void tick(Instant t) {
        now = t;
        for (VehicleState s : List.copyOf(fleet.states())) {
            Incident i = of(s.agentId());
            if (s.faulted() && (i == null || !i.fault())) i = fault(s, i);
            if (i == null) watch(s);
            else follow(i, s);
        }
    }

    private Incident fault(VehicleState s, Incident i) {
        String code = s.maintenance() == null ? null : s.maintenance().code();
        if (i == null) return report(s.agentId(), "fault", s.agentId() + " 장애" + (code == null ? "" : " (" + code + ")"), null, code);
        i.type = "fault"; // 이상 상황을 처리하던 차량이 고장 남
        i.code = code;
        i.recovered = false;
        return save(i);
    }

    Incident report(String agentId, String type, String what, String contact, String code) {
        Incident i = of(agentId);
        if (i != null) return i;
        i = new Incident();
        i.no = ++last;
        i.agentId = agentId;
        i.type = type;
        i.what = what;
        i.contact = contact;
        i.code = code;
        i.at = now;
        Mission m = engine.missionOf(agentId);
        i.missionId = m == null ? null : m.id;
        all.put(i.no, i);
        event(i, "incidentOpened", WARN, "관제 경고: " + what + ". 최대 권한을 줌");
        return save(i);
    }

    /** 차량이 보고한 것에서 이상 상황을 찾는다. */
    private void watch(VehicleState s) {
        if (engine.missionOf(s.agentId()) == null) return;
        String id = s.agentId();
        if (s.at().isBefore(now.minus(SILENT))) report(id, "silent", id + "에서 " + SILENT.toSeconds() + "초 넘게 소식이 없음", null, null);
        else if (s.hold() != null) engine.held(report(id, "safetyHold", id + "가 출발하지 않음: " + s.hold(), null, null), s.hold());
        else if (s.maintenance() != null && s.maintenance().unlocked()) report(id, "unlocked", id + "의 문이나 적재함이 명령 없이 열림", null, null);
        else if (blocked(s)) report(id, "blocked", id + "가 " + BLOCKED.toMinutes() + "분 넘게 나아가지 못함", null, null);
        else if (off(s) > OFF_ROUTE_M) report(id, "offRoute", id + "가 가야 할 길에서 " + Math.round(off(s)) + "m 벗어남", null, null);
    }

    private boolean blocked(VehicleState s) {
        if (s.mode() != VehicleState.Mode.MOVING || s.speedKph() > 0.5) {
            stuckSince.remove(s.agentId());
            return false;
        }
        return !stuckSince.computeIfAbsent(s.agentId(), k -> now).plus(BLOCKED).isAfter(now);
    }

    /** 이번 단계를 시작한 곳에서 가야 할 길까지의 거리 */
    private double off(VehicleState s) {
        Step step = engine.stepOf(s);
        if (step == null || step.type() != Step.Type.MOVE || s.mode() != VehicleState.Mode.MOVING) return 0;
        Leg leg = legs.get(s.agentId());
        if (leg == null || !leg.orderId.equals(s.orderId()) || leg.step != s.stepIndex()) {
            leg = new Leg(s.orderId(), s.stepIndex(), travel.route(Travel.mode(fleet.agent(s.agentId())), 10, s.x(), s.y(), step.x(), step.y()));
            legs.put(s.agentId(), leg);
        }
        double best = Double.MAX_VALUE;
        double[] x = leg.route.x(), y = leg.route.y();
        for (int i = 1; i < x.length; i++) {
            double dx = x[i] - x[i - 1], dy = y[i] - y[i - 1], len = dx * dx + dy * dy;
            double f = len == 0 ? 0 : Math.clamp(((s.x() - x[i - 1]) * dx + (s.y() - y[i - 1]) * dy) / len, 0, 1);
            best = Math.min(best, Math.hypot(s.x() - x[i - 1] - f * dx, s.y() - y[i - 1] - f * dy));
        }
        return x.length < 2 ? 0 : best;
    }

    private boolean over(Incident i, VehicleState s) {
        return switch (i.type) {
            case "fault" -> !s.faulted();
            case "silent" -> !s.at().isBefore(now.minus(SILENT));
            case "unlocked" -> s.maintenance() == null || !s.maintenance().unlocked();
            case "blocked" -> !blocked(s);
            case "safetyHold" -> s.hold() == null;
            case "orderHold" -> i.released || i.workDoneAt != null;
            case "offRoute" -> off(s) <= OFF_ROUTE_M / 2;
            default -> engine.contactSettled(i.missionId, i.contact, i.type);
        };
    }

    /** 차량의 답을 적고, 다 끝났으면 최대 권한을 거둔다. */
    private void follow(Incident i, VehicleState s) {
        VehicleState.Maintenance r = s.maintenance();
        if (i.stopAskedAt != null && i.diagnosis == null && r != null && r.diagnosis() != null) {
            i.diagnosis = r.diagnosis();
            event(i, "remoteStopped", INFO, i.agentId + " 원격 정지 완료. 진단: " + i.diagnosis);
            save(i);
        }
        if (i.restartAskedAt != null && r != null && r.restarted() != null) {
            i.restarted = r.restarted();
            i.restartAskedAt = null;
            event(i, "remoteRestarted", i.restarted ? INFO : WARN, i.agentId + " 원격 재기동 " + (i.restarted ? "성공" : "실패. 현장 출동 필요"));
            save(i);
        }
        if (i.dispatchAskedAt != null && i.dispatchedAt == null) {
            boolean allowed = r != null && r.manual(), silent = !i.dispatchAskedAt.plus(SILENT).isAfter(now);
            if (allowed || silent) {
                i.dispatchedAt = now;
                i.workerToken = Mission.newToken();
                event(i, "dispatched", allowed ? INFO : WARN, i.worker + "에게 " + i.agentId + " 출동을 지시함" + (allowed ? "" : ". 차량이 현장 조작을 허용했다는 답이 없어 현장에서 직접 멈춰야 함"));
                save(i);
            }
        }
        if (i.hold() && !i.proposed && !i.recovered && !i.at.plus(LONG_HOLD).isAfter(now) && engine.currentRun(i.agentId) != null) {
            i.proposed = true;
            event(i, "holdLong", ALERT, i.agentId + "의 출발 보류가 " + LONG_HOLD.toMinutes() + "분 넘게 이어짐. 계속 기다릴지, 결행할지, 대체편을 낼지 정해 주세요");
            save(i);
        }
        if (i.collecting != null && engine.settled(i.collecting)) i.collecting = null;
        if (i.transferring != null && !engine.transferring(i.transferring)) i.transferring = null;
        boolean before = i.recovered;
        boolean working = i.dispatchAskedAt != null && i.workDoneAt == null; // 현장요원의 조치 결과가 나와야 끝난다
        i.recovered = !i.excluded && !working && i.restartAskedAt == null && (i.fault() || i.stopAskedAt == null) && over(i, s);
        if (i.recovered != before) save(i);
        if (i.recovered && !before) {
            if (r != null && r.manual()) link.command(i.agentId, VehicleLink.Command.END_MANUAL);
            if (i.fault()) {
                if (i.stopAskedAt != null) engine.resumeAgent(i.agentId);
                engine.repaired(i.agentId);
            }
        }
        if (i.recovered && i.collecting == null && i.transferring == null) close(i);
    }

    private void close(Incident i) {
        i.closedAt = now;
        event(i, "incidentClosed", INFO, i.what + " 처리 끝. 최대 권한을 거둠");
        save(i);
        engine.sendHome(i.agentId); // 맡은 일이 있으면 그 일을 잇는다
    }

    // ---------- 관제 관리자와 현장요원 ----------

    Incident find(int no) {
        Incident i = all.get(no);
        if (i == null || i.isClosed()) throw new IllegalArgumentException("이미 끝났거나 없는 상황입니다");
        return i;
    }

    void stop(Incident i) {
        if (i.stopAskedAt != null) throw new IllegalArgumentException("이미 원격 정지를 요청했습니다");
        i.stopAskedAt = now;
        event(i, "remoteStop", INFO, i.agentId + " 원격 정지 요청");
        link.command(i.agentId, VehicleLink.Command.STOP);
        save(i);
    }

    void restart(Incident i) {
        if (i.restartAskedAt != null) throw new IllegalArgumentException("재기동 결과를 기다리는 중입니다");
        if (i.dispatchedAt != null && i.workDoneAt == null) throw new IllegalArgumentException("현장요원이 다루고 있어 원격으로 재기동할 수 없습니다");
        i.restartAskedAt = now;
        i.restarted = null;
        event(i, "remoteRestart", INFO, i.agentId + " 원격 재기동 요청");
        link.command(i.agentId, VehicleLink.Command.RESTART);
        save(i);
    }

    void dispatch(Incident i, String worker) {
        if (worker == null || worker.isBlank() || worker.length() > 40) throw new IllegalArgumentException("보낼 현장요원의 이름을 40자 안으로 넣어 주세요");
        if (i.dispatchAskedAt != null && i.workDoneAt == null) throw new IllegalArgumentException("이미 " + i.worker + "에게 출동을 요청했습니다");
        i.dispatchedAt = i.workDoneAt = null; // 조치하고도 고쳐지지 않아 다시 보낸다
        i.workerToken = i.report = null;
        i.excluded = false;
        i.worker = worker.strip();
        i.dispatchAskedAt = now;
        event(i, "dispatchAsked", INFO, i.agentId + " 현장 출동 요청 (" + i.worker + ")");
        link.command(i.agentId, VehicleLink.Command.ALLOW_MANUAL);
        save(i);
    }

    /** 원격으로 세워 둔 차량을 다시 움직이거나, 운용에서 뺀 차량을 되돌린다. */
    void resolve(Incident i) {
        if (i.dispatchAskedAt != null && i.workDoneAt == null) throw new IllegalArgumentException("현장요원의 조치가 끝난 뒤에 해 주세요");
        boolean stopped = i.stopAskedAt != null;
        i.released = i.type.equals("orderHold");
        i.excluded = false;
        i.stopAskedAt = null;
        if (stopped && !i.fault()) engine.resumeAgent(i.agentId);
        event(i, "incidentResolved", INFO, i.agentId + (i.released ? " 출발 보류를 풂" : stopped ? " 운행 재개" : " 운용 재개"));
        save(i);
    }

    void workDone(Incident i, boolean usable, String report) {
        atSite(i);
        if (i.workDoneAt != null) throw new IllegalArgumentException("이미 조치 결과를 알렸습니다");
        i.workDoneAt = now;
        i.report = report == null ? "" : report.strip().substring(0, Math.min(500, report.strip().length()));
        i.excluded = !usable;
        event(i, "workDone", usable ? INFO : ALERT, i.worker + "의 조치 결과: " + (usable ? "운용 가능" : "운용 제외") + (i.report.isEmpty() ? "" : ", " + i.report));
        if (!i.fault() && usable && i.stopAskedAt != null) {
            i.stopAskedAt = null;
            engine.resumeAgent(i.agentId);
        }
        save(i);
    }

    void atSite(Incident i) {
        if (i.dispatchedAt == null) throw new IllegalArgumentException("먼저 현장 출동을 지시해야 합니다");
    }

    Incident save(Incident i) {
        dirty.add(i);
        return i;
    }

    void event(Incident i, String type, EventLog.Level level, String text) {
        events.add(type, level, i.missionId, null, i.agentId, text);
    }
}
