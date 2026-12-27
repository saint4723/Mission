package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.ALERT;
import static io.github.saint4723.mobilityops.event.EventLog.Level.INFO;
import static io.github.saint4723.mobilityops.event.EventLog.Level.WARN;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.assign.Allocator;
import io.github.saint4723.mobilityops.assign.MatchingAllocator;
import io.github.saint4723.mobilityops.assign.Planner;
import io.github.saint4723.mobilityops.config.Area;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.LockerLink;
import io.github.saint4723.mobilityops.link.Order;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Call;
import io.github.saint4723.mobilityops.mission.Mission.Contact;
import io.github.saint4723.mobilityops.mission.Mission.Contact.Phase;
import io.github.saint4723.mobilityops.mission.Mission.Delivery;
import io.github.saint4723.mobilityops.mission.Mission.Request;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.RuleRun;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.StoreOrder;
import io.github.saint4723.mobilityops.mission.Mission.StoreOrder.OrderState;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.Mission.Disposition;
import io.github.saint4723.mobilityops.mission.Mission.Trip;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.mission.TemplateExpander;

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

    /** 새 호출의 도착 시각을 어림할 때 함께 따질 예약의 범위 */
    private static final Duration SOON = Duration.ofMinutes(30);
    /** 중계거점에서 만날 상대보다 얼마나 일찍 도착하게 할지 */
    private static final Duration MEET_MARGIN = Duration.ofMinutes(2);
    /** 연계 배송은 어림이 거칠어 이만큼은 늦는 것으로 보지 않는다 */
    private static final int RELAY_TOLERANCE_SEC = 120;
    /** 고장 난 PBV가 막고 있는 환적 자리는 언제 빌지 모르므로 이만큼 걸린다고 보고 어림한다 */
    private static final Duration BLOCKED_BAY = Duration.ofHours(1);
    /** 막힌 거점을 피할 길을 다시 찾아보는 간격 */
    private static final Duration DETOUR_RETRY = Duration.ofMinutes(1);
    /** 이보다 적게 빨라지면 거점을 바꾸지 않는다 */
    private static final Duration DETOUR_GAIN = Duration.ofMinutes(5);
    /** 거점에서 이 거리 안에 멈춘 PBV는 환적 자리에 있는 것으로 본다 */
    private static final double BAY_M = 10;
    /** 차량 자리마다 가까운 순서로 따져 볼 후보 수 */
    private static final int TEAM_CHOICES = 6;
    /** 도착하고 이만큼 지나도 타지 않으면 승객이 늦는 것으로 본다 */
    private static final Duration BOARDING = Duration.ofSeconds(90);
    /** 도착까지 이만큼 남으면 고객에게 곧 도착한다고 알린다 */
    private static final Duration ARRIVING = Duration.ofMinutes(3);
    /** 할당 시간의 목표 (과제의 정량 목표 1초) */
    private static final long SLOW_MS = 1000;
    /** 마쳤다고 알린 뒤 장치가 감지할 때까지 봐주는 시간, 닫으라고 한 뒤 문이 닫힐 때까지 봐주는 시간 */
    static final Duration SETTLE = Duration.ofSeconds(30), CLOSING = Duration.ofSeconds(15);
    /** 문이 열린 뒤 마쳤다고 알릴 때까지 봐주는 시간 */
    static final Duration SLOW_HANDS = Duration.ofMinutes(2);
    /** 돌려받을 사람을 이만큼 기다려도 나오지 않으면 운영자에게 알린다 */
    private static final int RETURN_WAIT_SEC = 600;
    /** 접점에서 생긴 문제가 이만큼 풀리지 않으면 이상 상황으로 보고 운영자에게 알린다 */
    static final Duration UNSETTLED = Duration.ofMinutes(3);
    /** 코드를 이만큼 틀리면 운영자에게 알린다 */
    private static final int WRONG_CODES = 5;
    /** 바꿔 끼운 알고리즘의 답을 쓸 수 없을 때 대신한다 */
    private static final Allocator SPARE = new MatchingAllocator();

    private final FleetRegistry fleet;
    private final Allocator allocator;
    private final CallPlanner calls;
    private final VehicleLink link;
    private final EventLog events;
    private final RelayPlanner relays;
    private final Travel travel;

    private final Map<String, Mission> missions = new LinkedHashMap<>();
    private final Set<Mission> dirty = new LinkedHashSet<>();
    private final List<Answer> simAnswers = new ArrayList<>(); // 저절로 받아들일 시험 주문
    private ConfigSnapshot config;
    private Instant now = Instant.EPOCH;
    private List<Mission> turns = List.of(); // 이번 처리에서 임무를 보는 차례 (Turns)
    private final Set<String> dispatched = new HashSet<>(); // 이번 처리에서 이미 차량을 찾아 본 배송
    private List<List<String>> revised = List.of(); // 마지막으로 다시 따졌을 때 가는 중이던 일과 빈 차량
    private String allocatorFault;
    /** 가맹점이 답하지 않으면 운영자에게 알릴 때까지, 시험 가맹점이 답할 때까지, 배차가 늦는다고 알릴 때까지 */
    private static final Duration STORE_ANSWER = Duration.ofMinutes(5), SIM_ANSWER = Duration.ofSeconds(20), LATE_DISPATCH = Duration.ofMinutes(5);
    /** 조리가 끝난 뒤 이 안에는 전달한다고 약속한다 */
    private static final Duration ORDER_MARGIN = Duration.ofMinutes(60);
    /** 서비스가 정하지 않았을 때 수령인을 기다리는 시간 (템플릿의 기본값) */
    private static final int HANDOVER_WAIT_MIN = 10;
    private static final int MAX_JOINED = 2, STORE_WAIT_SEC = 600;
    /** 정류장에서 이만큼 늦게 떠나면 다음 정류장에는 이 시간(초)만 머무른다 */
    private static final Duration HURRY = Duration.ofMinutes(1);
    private static final int SHORT_DWELL_SEC = 15;
    /** 결행한 차량이나 갈아태우는 차량이 문을 열어 두는 시간(초) */
    private static final int LET_OFF_SEC = 60;
    /** 대체편을 맡을 차량을 찾는 가장 긴 시간 */
    private static final Duration REPLACING = Duration.ofMinutes(10);
    /** 운용 형태를 바꾸라고 하고 답을 기다리는 시간 */
    private static final Duration FORM_ANSWER = Duration.ofSeconds(10);
    private final List<RunNotice> runNotices = new ArrayList<>();
    private final Map<String, Ask> formAsks = new HashMap<>();
    private static final int MAX_VIAS = 3, VIA_SEC = 120;
    /** 탄 뒤에 취소하면 이만큼은 더 가서 세운다 */
    private static final double STOP_AHEAD_M = 100;
    /** 고장 난 차량의 승객이 어떻게 할지 고를 때까지 기다리는 시간 */
    private static final Duration CHOOSING = Duration.ofMinutes(2);

    private final Incidents incidents;
    private final LockerDesk desk;
    private final Rides rides;
    private final Loads loads;
    private final PlatformProperties.Waiting waiting;
    private Contact closing; // 인계를 확정하는 중인 접점. 그동안의 고객 알림은 문이 닫힌 뒤로 미룬다
    private long allocationMs; // 마지막 할당에서 후보를 추리고 이동 시간을 구해 짝을 정하기까지 걸린 시간
    private int homeSeq;
    private final Set<String> freed = new LinkedHashSet<>(); // 이번 처리에서 태스크를 마친 차량. 이어서 할 일이 없으면 처리 끝에 거점으로 보낸다
    private Map<String, List<Bays.Visit>> bayPlan; // 임무마다 환적 자리를 차지할 시간. 필요할 때 한 번 어림해 다음 처리까지 쓴다

    public MissionEngine(FleetRegistry fleet, Allocator allocator, VehicleLink link, EventLog events, RelayPlanner relays, Travel travel, PlatformProperties props, LockerLink lockers, CallPlanner calls, Planner planner) {
        this.calls = calls;
        this.fleet = fleet;
        this.allocator = allocator;
        this.link = link;
        this.events = events;
        this.relays = relays;
        this.travel = travel;
        this.waiting = props.waiting();
        this.desk = new LockerDesk(this, lockers, link, planner);
        this.rides = new Rides(this, fleet, link);
        this.loads = new Loads(missions.values(), fleet, travel);
        this.incidents = new Incidents(this, fleet, link, events, travel);
    }

    // ---------- 바깥에서 부르는 일 ----------

    public void configure(ConfigSnapshot c) {
        config = c;
        bayPlan = null;
    }

    /** 시계를 맞춘다. 서버를 켜거나 시뮬레이션을 새로 시작한 직후에는 아직 tick이 없었다. */
    public void clock(Instant t) {
        now = t;
        bayPlan = null;
        loads.clock(t);
    }

    public void clear() {
        runNotices.clear();
        formAsks.clear();
        simAnswers.clear();
        missions.clear();
        freed.clear();
        incidents.clear();
        bayPlan = null;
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
        bayPlan = null;
        missions.put(m.id, m);
        StoreOrder order = m.delivery == null ? null : m.delivery.order;
        event("missionCreated", INFO, m, null, null, order != null ? m.title + " 접수: " + order.name + "의 답을 기다림 (" + order.items + ")" : m.delivery != null ? m.title + " 접수: " + m.delivery.pickupName + "에서 싣고 " + hm(m.delivery.deadline) + "까지 전달"
                + (m.relay == null ? "" : ", " + RelayPlanner.label(m.relay.method) + " (" + String.join(", ", m.relay.hubs.stream().map(Mission.HubStop::name).toList()) + ")")
                : m.call != null ? m.title + " 접수: " + m.call.passengers + "명, " + (m.call.reservedAt == null ? "" : "예약, ") + "탑승 예정 " + hm(m.call.deadline)
                : "임무 접수: " + m.title + ", " + m.trips.size() + "회 운행, 차량 " + m.tasks.stream().mapToInt(t -> t.slot).distinct().count() + "대");
        if (m.warning != null) event("planWarning", WARN, m, null, null, m.title + ": " + m.warning);
        state(m, State.PLANNED);
        if (m.call != null && m.call.onHold) tell(m, null, m.title + " 접수. 지금 보낼 차량이 없어 기다립니다. 차량이 나는 대로 알리고, " + hm(m.call.latestPickup) + "까지 보내지 못하면 끝냅니다");
        if (m.call != null) share(m, "차량을 부름. " + (m.call.onHold ? "지금 보낼 차량이 없어 기다리는 중" : (m.call.reservedAt == null ? "" : "예약, ") + "탑승 예정 " + hm(m.call.deadline)));
        if (m.call != null && m.call.onHold) return;
        if (order != null) tell(m, null, m.title + " 접수. " + order.name + "이(가) 주문을 받으면 알려 드립니다");
        else if (LockerDesk.awaitingDeposit(m)) askDeposit(m, " 접수. ");
        else if (m.request() != null) tell(m, null, m.title + " 접수" + (m.call == null ? ", " + hm(m.delivery.deadline) + "까지 전달" : (m.call.reservedAt == null ? "" : ". 예약") + ", 탑승 예정 " + hm(m.call.deadline)));
    }

    private void askDeposit(Mission m, String what) {
        tell(m, null, m.title + what + m.delivery.from.place() + "을 잡아 두었습니다. 비밀번호로 열어 " + hm(m.delivery.from.at.plus(LockerDesk.DEPOSIT_LIMIT)) + "까지 물품을 넣어 주세요");
    }

    /** 요청한 고객이나 승객에게 알린다. 고객 화면에 나온다. */
    void tell(Mission m, Task t, String text) {
        text = wording(m, text);
        if (closing != null) { // 문이 닫혀 인계가 끝난 뒤에 알린다
            closing.notice = text;
            return;
        }
        event("notice", INFO, m, t, t == null ? null : t.agentId, (m.call != null ? "승객" : "고객") + " 알림: " + text);
    }

    /** 승객이 정한 보호자에게 알린다. 정하지 않았으면 아무 일도 하지 않는다. 보호자에게는 접수, 탑승, 하차와 운행이 달라진 것만 알린다. */
    private void share(Mission m, String text) {
        if (m.call == null || m.call.guardianToken == null) return;
        m.call.guardianNotices.add(new Mission.Notice(now, text));
        dirty.add(m);
        event("guardianNotice", INFO, m, null, null, "보호자 알림: " + text);
    }

    /** 승객이 보호자에게 그만 보여 준다. */
    public void stopSharing(String missionId) {
        Mission m = missions.get(missionId);
        if (m == null || m.call == null || m.call.guardianToken == null) throw new IllegalArgumentException("보호자에게 보여 주고 있지 않습니다");
        m.call.guardianToken = null;
        dirty.add(m);
        event("guardianStopped", INFO, m, null, null, m.title + ": 승객이 보호자에게 그만 보여 주기로 함");
    }

    /** 서버를 다시 켰을 때: 진행 중이던 주문을 하던 단계부터 다시 보낸다. */
    public void restore(List<Mission> list) {
        for (Mission m : list) {
            missions.put(m.id, m);
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) if (t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED) send(t);
        }
    }

    public long allocationMs() {
        return allocationMs;
    }

    public Incidents incidents() {
        return incidents;
    }

    public boolean busy(String agentId) {
        if (incidents.holds(agentId)) return true;
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            if (agentId.equals(m.disposeFor) || m.delivery != null && agentId.equals(m.delivery.transferFrom)) return true; // 화물이 실려 있다
            if (m.call != null && agentId.equals(m.call.strandedIn)) return true; // 고쳐져도 승객이 옮겨 탈 때까지 움직이지 않는다
            for (Task t : m.tasks) if (agentId.equals(t.agentId) && !t.state.isFinal()) return true;
        }
        return false;
    }

    /** 하던 일이 남았는지. 다음 임무를 받았어도 아직 떠날 때가 아니면 하던 일이 없는 것이라, 중계거점 자리를 막지 않게 거점으로 보낸다 */
    private boolean engaged(String agentId) {
        if (incidents.holds(agentId)) return true;
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            if (agentId.equals(m.disposeFor) || m.delivery != null && agentId.equals(m.delivery.transferFrom)) return true;
            if (m.call != null && agentId.equals(m.call.strandedIn)) return true;
            List<Task> own = m.tasks.stream().filter(t -> agentId.equals(t.agentId)).toList();
            if (own.stream().anyMatch(t -> !t.state.isFinal()) && own.stream().anyMatch(t -> t.state != TaskState.WAITING)) return true;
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

    /** 차량을 기다리는 차례를 바꾼다. 이미 차량을 받은 배송이면 차량을 다시 찾게 될 때에만 쓰인다. */
    public void prioritize(String id, int priority) {
        Mission m = active(id);
        if (m.delivery == null) throw new IllegalArgumentException("배송의 우선순위만 바꿀 수 있습니다");
        if (priority < Delivery.URGENT || priority > Delivery.LOW) throw new IllegalArgumentException("우선순위는 1에서 9 사이로 넣어 주세요");
        if (m.delivery.priority == priority) return;
        int before = m.delivery.priority;
        m.delivery.priority = priority;
        dirty.add(m);
        event("priorityChanged", INFO, m, null, null, "운영자가 " + m.title + "의 우선순위를 " + Delivery.priorityName(before) + "에서 " + Delivery.priorityName(priority) + "으로 바꿈");
    }

    public void cancel(String id) {
        cancelAs(active(id), "operator");
    }

    /** 고객이 스스로 취소할 수 있는지. 배송은 마지막 인계 전까지, 호출은 타기 전까지 받는다. */
    public static boolean customerCanCancel(Mission m) {
        if (m.request() == null || m.request().result != null || m.state.isFinal() || m.cancelBy != null) return false;
        return m.call != null ? !m.call.stranded && (!m.call.onboard || canChange(m, "destination")) : !m.delivery.returning && !m.cancelled && !recovering(m);
    }

    public void cancelByCustomer(String id) {
        Mission m = active(id);
        if (!customerCanCancel(m)) throw new IllegalArgumentException(m.cancelBy != null || m.cancelled ? "이미 취소하는 중입니다" : m.call != null ? "이미 내릴 곳에 닿았거나 끝내는 중이라 취소할 수 없습니다" : "이미 화물을 돌려보내고 있어 취소할 수 없습니다");
        cancelAs(m, "customer");
    }

    /** 인계하는 중이거나 로봇이 PBV에 타고 있으면 끝난 뒤로 미루고, 화물을 실었으면 되가져간다. */
    private void cancelAs(Mission m, String by) {
        if (m.call != null && m.call.stranded) throw new IllegalArgumentException("승객이 고장 난 차량에 있어 취소할 수 없습니다. 장애 처리에서 정해 주세요");
        if (m.request() != null && m.request().result != null) throw new IllegalArgumentException("이미 인계가 끝나 취소할 수 없습니다");
        if (m.cancelled || m.cancelBy != null) throw new IllegalArgumentException("이미 취소하는 중입니다");
        if (midway(m)) {
            m.cancelBy = by;
            dirty.add(m);
            event("cancelDeferred", INFO, m, null, null, (by.equals("operator") ? "운영자" : "고객") + "의 취소를 받음. 하고 있는 인계나 환적이 끝나면 처리함");
            tell(m, null, "취소를 받음. 하고 있는 인계가 끝나면 처리합니다");
            return;
        }
        if (m.call != null && m.call.onboard) {
            endEarly(m, by);
            return;
        }
        if (recovering(m)) throw new IllegalArgumentException("현장요원이 보관함에서 회수하는 중이라 취소할 수 없습니다");
        if (m.relay == null && m.delivery != null && m.delivery.stored() != null) {
            cancelStored(m, by);
            return;
        }
        boolean operator = by.equals("operator");
        String type = operator ? "operatorCancel" : "customerCancel", why = operator ? "운영자가 임무를 취소함" : "고객이 요청을 취소함";
        if (m.request() != null) why += " (" + cancelStage(m) + ")";
        String holder = m.delivery == null ? null : m.relay != null ? m.relay.holder : m.delivery.loaded ? m.tasks.getFirst().agentId : null;
        if (holder != null && !fleet.state(holder).faulted()) {
            m.cancelled = true;
            takeBack(m, holder, type, operator ? WARN : INFO, why);
        }
        else cancel(m, type, operator ? WARN : INFO, why);
    }

    /** 화물이 보관함에 있을 때의 취소. 보낸 보관함이면 넣은 분이 되찾아 가고, 받는 보관함이면 현장요원이 회수한다. */
    private void cancelStored(Mission m, String by) {
        Delivery d = m.delivery;
        if (d.returning) throw new IllegalArgumentException("이미 보내는 분에게 되돌려 놓은 화물입니다");
        event(by.equals("operator") ? "operatorCancel" : "customerCancel", by.equals("operator") ? WARN : INFO, m, null, null, (by.equals("operator") ? "운영자가 임무를" : "고객이 요청을") + " 취소함 (" + cancelStage(m) + ")");
        m.cancelled = true;
        m.held = false;
        m.rules.clear();
        dirty.add(m);
        if (d.stored() == d.to) {
            desk.recover(m, "요청이 취소됨"); // 로봇은 하던 대로 거점에 돌아간다
            return;
        }
        Set<String> agents = agentsOf(m);
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        d.returning = true;
        desk.takeBack(m, now, config);
        for (String a : agents) {
            link.command(a, VehicleLink.Command.CANCEL_ORDER);
            if (!fleet.state(a).faulted()) sendHome(a);
        }
    }

    private static boolean recovering(Mission m) {
        return m.contacts.containsKey(Lockers.RECOVER);
    }

    /** 로봇이 이미 보관함에 넣어, 로봇이 할 일은 끝났는지 */
    private static boolean dropped(Mission m) {
        Delivery d = m.delivery;
        return d != null && m.relay == null && (d.to != null && d.to.full || d.back != null && d.back.full || d.result != null);
    }

    /** 문을 연 뒤 닫을 때까지, 또는 차량끼리 화물이나 로봇을 옮기는 동안 */
    private static boolean midway(Mission m) {
        if (m.disposeFor != null || m.delivery != null && m.delivery.transferFrom != null) return true; // 화물이 고장 난 차량에 있다
        if (m.contacts.values().stream().anyMatch(c -> c.phase.compareTo(Phase.ARRIVED) > 0 && c.phase != Phase.DONE)) return true;
        return m.relay != null && (m.relay.ridingIn != null || m.relay.ride != null && m.relay.ride.agentId != null || m.tasks.stream().anyMatch(t -> t.state == TaskState.RUNNING && t.progress < t.steps.size() && switch (t.steps.get(t.progress).type()) {
            case GIVE, RECEIVE, BOARD, ALIGHT, DROP -> true;
            default -> false;
        }));
    }

    /** 위약을 정할 때 쓸 취소 시점 */
    private static String cancelStage(Mission m) {
        if (m.tasks.stream().allMatch(t -> t.agentId == null)) return "배차 전";
        if (m.relay == null && m.delivery != null && m.delivery.stored() != null) return m.delivery.stored() == m.delivery.from ? "보관함에 맡긴 뒤" : "받는 보관함에 넣은 뒤";
        if (m.delivery != null && (m.delivery.loaded || m.delivery.transferFrom != null || m.relay != null && m.relay.heldAt != null)) return "화물을 실은 뒤";
        return m.contacts.values().stream().anyMatch(c -> c.phase == Phase.ARRIVED) ? "차량이 도착한 뒤" : "차량이 가는 중";
    }

    /** 미뤄 둔 취소를 처리한다. 그사이 인계가 끝나 취소할 것이 없으면 그렇다고 알린다. */
    private void cancelDeferred(Mission m) {
        if (m.cancelBy == null || m.state.isFinal() || midway(m)) return;
        String by = m.cancelBy;
        m.cancelBy = null;
        dirty.add(m);
        if (m.request().result == null && (m.call == null || !m.call.stranded && (!m.call.onboard || canChange(m, "destination"))) && !(m.delivery != null && m.delivery.returning)) {
            cancelAs(m, by);
            return;
        }
        String why = m.call != null ? m.call.stranded ? "고장 난 차량에 타고 있어" : "이미 내릴 곳에 닿아" : m.delivery.returning ? "이미 화물을 돌려보내고 있어" : "이미 전달이 끝나";
        event("cancelRefused", INFO, m, null, null, m.title + ": " + why + " 취소하지 않음");
        tell(m, null, why + " 취소하지 못했습니다");
    }

    /** 화물을 실은 뒤의 취소: 화물을 실은 차량만 남겨, 보낸 사람이나 거점에 돌려주고 취소로 끝낸다. */
    private void takeBack(Mission m, String holder, String type, EventLog.Level level, String why) {
        m.held = false;
        m.rules.clear();
        Task t = m.tasks.stream().filter(o -> holder.equals(o.agentId) && !o.state.isFinal()).min(Comparator.comparing(o -> o.state == TaskState.WAITING)).orElseThrow();
        Set<String> others = agentsOf(m);
        others.remove(holder);
        for (Task o : m.tasks) if (o != t && !o.state.isFinal()) finish(o, TaskState.FAILED);
        halt(m, holder);
        boolean loader = m.tasks.stream().anyMatch(o -> holder.equals(o.agentId) && o.steps.stream().anyMatch(s -> TemplateExpander.PICKUP.equals(s.contact()) || Lockers.TO_ROBOT.equals(s.contact()) || TemplateExpander.TRANSFER.equals(s.contact())));
        m.delivery.returnToBase = !loader; // 중간에 넘겨받은 차량은 보낸 곳까지 갈 수 없을 수 있어 자기 거점으로 가져간다
        t.steps = new ArrayList<>(t.steps.subList(0, t.progress));
        t.after.clear();
        t.syncWith.clear();
        t.staffHours.clear();
        t.arriveWith = t.hub = t.bay = null;
        String to = bringBack(m, t);
        event(type, level, m, t, holder, why + ". 화물을 " + to + "(으)로 되가져감");
        tell(m, t, (m.cancelled ? "요청이 취소됨. " : "") + "화물을 " + to + "(으)로 되가져갑니다");
        again(m, t);
        for (String a : others) {
            halt(m, a);
            VehicleState s = fleet.state(a);
            if (s != null && !s.faulted()) sendHome(a);
        }
    }

    /** 시계가 멈춘 사이 약속한 때가 지난 요청은 이제 와서 보내지 않는다. 이미 태웠거나 화물을 받은 것은 끝까지 한다. */
    public void expire() {
        for (Mission m : List.copyOf(missions.values())) {
            if (!customerCanCancel(m) || m.delivery != null && (m.delivery.loaded || m.delivery.keepTrying || m.delivery.stored() != null || m.relay != null && m.relay.heldAt != null) || !now.isAfter(m.call != null ? m.call.latestPickup : m.delivery.deadline)) continue;
            cancel(m, "requestExpired", ALERT, m.title + ": 서버가 멈춘 사이 약속한 시각이 지나 취소함. 고객 안내 필요");
        }
    }

    /** 끝난 임무 가운데 before 전에 시작한 요청과 routesBefore 전에 시작한 노선 임무를 내려놓는다. DB에는 남는다. */
    public void forget(Instant before, Instant routesBefore) {
        missions.values().removeIf(m -> m.state.isFinal() && !dirty.contains(m) && m.startAt.isBefore(m.request() == null ? routesBefore : before));
    }

    void cancel(Mission m, String type, EventLog.Level level, String why) {
        m.cancelling = true;
        Set<String> agents = agentsOf(m);
        m.held = false;
        m.rules.clear();
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        for (Trip t : m.trips) {
            if (t.state == TripState.PLANNED) t.state = TripState.CANCELLED;
            if (t.state == TripState.RUNNING) t.state = TripState.INTERRUPTED;
        }
        if (m.request() != null && m.request().result == null) fail(m);
        boolean stuck = m.delivery != null && m.delivery.loaded;
        StoreOrder order = m.delivery == null ? null : m.delivery.order;
        if (m.delivery != null) m.delivery.orders().stream().filter(o -> !o.loaded && o.state.compareTo(OrderState.ACCEPTED) <= 0).forEach(o -> o.state = OrderState.CANCELLED);
        if (order != null && order.state == OrderState.REJECTED) tell(m, null, order.name + "이(가) 주문을 받지 못해 끝냅니다. 까닭: " + order.reason);
        else if (m.request() != null) tell(m, null, "요청이 취소됨");
        share(m, "요청이 취소됨");
        event(type, stuck ? ALERT : level, m, null, null, why + (stuck ? ". 화물이 " + (m.relay != null ? m.relay.holder + "에" : "로봇에") + " 실린 채 거점으로 돌아가므로 거점에서 내려야 함" : ""));
        if (parcelAt(m) != null) event("parcelLeft", ALERT, m, null, null, m.title + " 화물이 " + parcelAt(m) + "에 남아 있어 운영자가 찾아야 함");
        state(m, State.CANCELLED);
        for (String a : agents) {
            halt(m, a);
            VehicleState s = fleet.state(a);
            if (s != null && !s.faulted()) sendHome(a);
        }
    }

    // ---------- 진행 중 변경 ----------

    /** 이 접점을 아직 바꿀 수 있는지. 그곳에 도착하기 전까지 받는다 */
    public static boolean canChange(Mission m, String what) {
        if (m.request() == null || m.request().result != null || m.state.isFinal() || m.cancelled || m.cancelBy != null || m.disposeFor != null) return false;
        Delivery d = m.delivery;
        if (d != null) {
            if (d.returning || d.transferFrom != null) return false;
            if ("destination".equals(what)) return waiting(m, end(m));
            return "pickup".equals(what) && m.relay == null && d.order == null && !d.loaded && m.rules.isEmpty() && waiting(m, d.from != null ? Lockers.DEPOSIT : TemplateExpander.PICKUP);
        }
        if (m.call.stranded || m.call.endEarly) return false;
        return "pickup".equals(what) ? !m.call.onboard && m.call.boardedAt == null && waiting(m, TemplateExpander.BOARDING) : waiting(m, TemplateExpander.ALIGHTING);
    }

    private static boolean waiting(Mission m, String key) {
        Contact c = m.contacts.get(key);
        if (c == null || c.phase != Phase.WAITING) return false;
        if (key.equals(Lockers.DEPOSIT)) return true;
        Task go = m.goes(key);
        return go.state == TaskState.WAITING || !go.state.isFinal() && go.progress <= go.lastMove(key); // 막 도착해 아직 보고를 받지 못한 때도 안 된다
    }

    /**
     * 요청의 접점을 바꾸고, 차량이 그 단계를 하고 있으면 새 주문을 보낸다.
     *
     * @param what   destination, pickup, via(호출만, 경유지를 더함)
     * @param locker 배송의 접점을 무인보관함으로 바꾸면 그 id. 이때 to는 쓰지 않는다
     */
    public void change(String id, String what, DeliveryPlanner.Point to, String locker, boolean operator) {
        Mission m = active(id);
        if (!List.of("destination", "pickup", "via").contains(what) || m.request() == null || m.call == null && what.equals("via")) throw new IllegalArgumentException("바꿀 수 없는 것입니다: " + what);
        if (!canChange(m, what)) throw new IllegalArgumentException("이미 도착했거나 끝내는 중이라 바꿀 수 없습니다. 하던 대로 진행합니다");
        if (locker != null && !locker.isBlank()) {
            toLocker(m, what, locker, operator ? "운영자가 " : "고객이 ");
            return;
        }
        if (to == null) throw new IllegalArgumentException("바꿀 곳을 골라 주세요");
        DeliveryPlanner.Point p = to;
        if (m.call != null) p = calls.spot(config, m.serviceId, to);
        else if (!Area.contains(Docs.maps(config.services().get(m.serviceId), "area"), to.x(), to.y())) throw new IllegalArgumentException("서비스 구역 밖입니다");
        else p = DeliveryPlanner.stop(config, m.serviceId, to);
        boolean door = m.delivery != null && (what.equals("pickup") ? m.delivery.from : m.delivery.to) != null; // 보관함에서 문 앞으로
        String who = operator ? "운영자가 " : "고객이 ";
        if (what.equals("via")) {
            addVia(m, p);
            event("viaAdded", INFO, m, null, null, m.title + ": " + who + "경유지를 더함");
        } else {
            if (door) toDoor(m, what, p);
            else move(m, what, p);
            event("contactChanged", INFO, m, null, null, m.title + ": " + who + (what.equals("pickup") ? m.call != null ? "탑승지를" : "보내는 곳을" : m.call != null ? "하차지를" : "받는 곳을") + " 바꿈");
        }
        Instant at = eta(m);
        if (m.call != null) share(m, (what.equals("via") ? "경유지를 더함" : what.equals("pickup") ? "탈 곳을 바꿈" : "내릴 곳을 바꿈") + (at == null ? "" : (m.call.onboard ? ". 도착 예상 " : ". 차량 도착 예상 ") + hm(at)));
        tell(m, null, (what.equals("via") ? "경유지를 더함" : what.equals("pickup") ? m.call != null ? "탈 곳을 바꿈" : "보내는 곳을 바꿈. 로봇에 실을 때 쓸 비밀번호도 새로 만듦" : m.call != null ? "내릴 곳을 바꿈" : "받는 곳을 바꿈. 받을 때 쓸 코드도 새로 만듦") + (at == null ? "" : (m.call != null && !m.call.onboard ? ". 차량 도착 예상 " : ". 도착 예상 ") + hm(at)));
    }

    /** 배송의 접점을 무인보관함으로 바꾼다. */
    private void toLocker(Mission m, String what, String locker, String who) {
        if (m.delivery == null || m.relay != null) throw new IllegalArgumentException("이 요청은 무인보관함으로 바꿀 수 없습니다");
        Delivery d = m.delivery;
        boolean pickup = what.equals("pickup");
        Mission.Cell old = pickup ? d.from : d.to, other = pickup ? d.to : d.from;
        if (old != null && old.locker.equals(locker) || other != null && other.locker.equals(locker)) throw new IllegalArgumentException("이미 이 배송에 쓰는 보관함입니다. 다른 보관함을 골라 주세요");
        Mission.Cell cell = Lockers.pick(config, m.serviceId, locker, d.size, d.temperature, lockers(), now);
        if (pickup) {
            release(m);
            desk.left(m, Lockers.DEPOSIT);
            Lockers.pickUpAt(m, cell);
        } else {
            Task go = m.goes(end(m));
            Lockers.deliverTo(m, cell);
            if (go.state == TaskState.RUNNING || go.state == TaskState.ASSIGNED) newOrder(go);
        }
        d.soonNotified = d.riskNotified = false;
        dirty.add(m);
        event("contactChanged", INFO, m, null, null, m.title + ": " + who + (pickup ? "보내는 곳을 " : "받는 곳을 ") + cell.place() + "(으)로 바꿈");
        if (pickup) askDeposit(m, "의 보내는 곳을 바꿈. ");
        else tell(m, null, "받는 곳을 " + cell.name + "(으)로 바꿈. 로봇이 넣으면 알려 드립니다" + (eta(m) == null ? "" : ". 도착 예상 " + hm(eta(m))));
    }

    /** 보관함을 쓰려던 접점을 문 앞으로 바꾼다. */
    private void toDoor(Mission m, String what, DeliveryPlanner.Point p) {
        Delivery d = m.delivery;
        if (what.equals("pickup")) {
            ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
            if (fleet.candidates(config.assignedAgents(m.serviceId, local.toLocalDate(), local.toLocalTime()), FleetRegistry.need(m, m.tasks.getFirst()), this::busy).agents().isEmpty())
                throw new IllegalArgumentException("지금 문 앞으로 보낼 수 있는 로봇이 없습니다. 보관함에 넣어 주세요");
            d.deadline = d.deadline.plus(Duration.between(d.from.at, now));
            desk.left(m, Lockers.DEPOSIT);
            Lockers.pickUpAtDoor(m, p.x(), p.y());
            keepTrying(m);
        } else {
            Task go = m.goes(end(m));
            Lockers.deliverToDoor(m, p.x(), p.y(), Docs.get(config.services().get(m.serviceId), "robotDelivery", "handoverWaitMin") instanceof Number n ? n.intValue() : HANDOVER_WAIT_MIN);
            if (go.state == TaskState.RUNNING || go.state == TaskState.ASSIGNED) newOrder(go);
        }
        d.soonNotified = d.riskNotified = false;
        dirty.add(m);
    }

    /** 싣기 전인 배송의 로봇을 놓아준다. */
    private void release(Mission m) {
        Set<String> agents = agentsOf(m);
        for (Task t : m.tasks) {
            rewind(t);
            t.agentId = null;
        }
        agents.forEach(this::sendHome);
    }

    /** 접점의 코드를 새로 만들고 그곳으로 가는 단계의 위치를 바꾼다. */
    private void move(Mission m, String what, DeliveryPlanner.Point p) {
        Request r = m.request();
        boolean pickup = what.equals("pickup");
        String key = pickup ? m.call != null ? TemplateExpander.BOARDING : TemplateExpander.PICKUP : m.call != null ? TemplateExpander.ALIGHTING : TemplateExpander.DESTINATION;
        Contact old = m.contacts.get(key);
        m.contacts.put(key, Contact.of(old.who, old.staff, old.method));
        Task there = m.goes(key);
        int i = there.lastMove(key);
        there.steps = new ArrayList<>(there.steps);
        there.steps.set(i, there.steps.get(i).at(p.x(), p.y()));
        if (pickup) {
            r.pickupX = p.x();
            r.pickupY = p.y();
            if (m.call != null) m.call.pickupMovedM = 0;
            else m.delivery.pickupName = "픽업지";
        } else {
            r.destX = p.x();
            r.destY = p.y();
            if (m.call != null) m.call.dropoffMovedM = 0;
        }
        r.soonNotified = r.riskNotified = false;
        dirty.add(m);
        if (there.state == TaskState.RUNNING || there.state == TaskState.ASSIGNED) newOrder(there);
        rearrange(there.agentId);
        if (!pickup || m.call == null || m.call.reservedAt != null) return;
        Instant at = there.agentId == null ? m.call.onHold ? null : earliestPickup(m) : callEta(m);
        if (at == null) return;
        if (at.isAfter(m.call.latestPickup)) m.call.latestPickup = at;
        CallPlanner.promise(m, at);
    }

    /** 내릴 곳에 가기 바로 전에 들를 곳을 더한다. 타고 내리는 것은 부른 사람이 화면에서 승인한다. */
    private void addVia(Mission m, DeliveryPlanner.Point p) {
        long count = m.contacts.keySet().stream().filter(k -> k.startsWith(TemplateExpander.VIA)).count();
        if (count >= MAX_VIAS) throw new IllegalArgumentException("경유지는 " + MAX_VIAS + "곳까지 더할 수 있습니다");
        String key = TemplateExpander.VIA + (count + 1);
        Task t = m.goes(TemplateExpander.ALIGHTING);
        int i = t.lastMove(TemplateExpander.ALIGHTING);
        m.contacts.put(key, Contact.of("경유지 승객", false, "app"));
        t.steps = new ArrayList<>(t.steps);
        t.steps.add(i, Step.act(Step.Type.LET_OFF, VIA_SEC, null, null).contact(key));
        t.steps.add(i, Step.move(p.x(), p.y(), "경유지", null, t.steps.get(i + 1).maxSpeedKph(), null));
        m.request().soonNotified = false;
        dirty.add(m);
        if (t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED) newOrder(t);
    }

    /** 다른 차량이 이어받을 때 이미 들른 경유지는 다시 가지 않는다. */
    private static List<Step> withoutDoneVias(Mission m, List<Step> steps) {
        List<Step> out = new ArrayList<>();
        for (Step s : steps) {
            Contact c = s.contact() == null || !s.contact().startsWith(TemplateExpander.VIA) ? null : m.contacts.get(s.contact());
            if (c != null && c.phase.compareTo(Phase.CONFIRMED) >= 0) out.removeLast(); // 그곳으로 가는 이동
            else out.add(s);
        }
        return out;
    }

    /** 고객이 경유지에서 문을 열라고 한다. */
    public void openByCustomer(String id, String key) {
        Mission m = active(id);
        Contact c = m.contacts.get(key);
        if (c == null || !"app".equals(c.method)) throw new IllegalArgumentException("없는 접점: " + key);
        if (c.phase != Phase.ARRIVED) throw new IllegalArgumentException("차량이 경유지에 도착한 뒤에 눌러 주세요");
        c.approved = true;
        dirty.add(m);
    }

    /** 탄 뒤의 취소: 그 자리에 멈추지 않고, 가던 길에서 설 수 있는 가까운 곳에 내려 준다. */
    private void endEarly(Mission m, String by) {
        if (!canChange(m, "destination")) throw new IllegalArgumentException("이미 내릴 곳에 닿아 취소할 수 없습니다");
        Task ride = m.goes(TemplateExpander.ALIGHTING);
        VehicleState v = fleet.state(ride.agentId);
        DeliveryPlanner.Point at = CallPlanner.stop(config, m.serviceId, ahead(ride, v));
        int i = ride.lastMove(TemplateExpander.ALIGHTING);
        List<Step> steps = new ArrayList<>(ride.steps.subList(0, ride.progress)); // 남은 경유지는 들르지 않는다
        steps.addAll(ride.steps.subList(Math.max(i, ride.progress), ride.steps.size()));
        ride.steps = steps;
        m.contacts.entrySet().removeIf(e -> e.getKey().startsWith(TemplateExpander.VIA) && e.getValue().phase == Phase.WAITING);
        move(m, "destination", at);
        m.call.endEarly = true;
        event(by.equals("operator") ? "operatorCancel" : "customerCancel", by.equals("operator") ? WARN : INFO, m, ride, ride.agentId, m.title + ": " + (by.equals("operator") ? "운영자" : "승객") + "의 뜻으로 가까운 곳에 내려 줌");
        share(m, "승객이 중간에 내리기로 함. 가까운 안전한 곳에 내려 줍니다" + (callEta(m) == null ? "" : ". " + hm(callEta(m)) + "쯤 도착"));
        tell(m, ride, "취소를 받음. 가까운 안전한 곳에 내려 드립니다" + (callEta(m) == null ? "" : ". " + hm(callEta(m)) + "쯤 도착"));
    }

    /** 가던 길에서 바로 멈추지 않아도 되는 만큼 앞의 지점 */
    private DeliveryPlanner.Point ahead(Task t, VehicleState v) {
        Step go = t.steps.stream().skip(t.progress).filter(s -> s.type() == Step.Type.MOVE).findFirst().orElse(null);
        if (go == null) return new DeliveryPlanner.Point(v.x(), v.y());
        var r = travel.route(Travel.mode(fleet.agent(t.agentId)), 30, v.x(), v.y(), go.x(), go.y());
        double left = STOP_AHEAD_M;
        for (int i = 1; i < r.x().length; i++) {
            double d = Math.hypot(r.x()[i] - r.x()[i - 1], r.y()[i] - r.y()[i - 1]);
            if (d >= left) return new DeliveryPlanner.Point(r.x()[i - 1] + (r.x()[i] - r.x()[i - 1]) * left / d, r.y()[i - 1] + (r.y()[i] - r.y()[i - 1]) * left / d);
            left -= d;
        }
        return new DeliveryPlanner.Point(go.x(), go.y());
    }

    // ---------- 가맹점 주문 ----------

    /** 로봇을 찾아도 되는지. 가게 주문은 가맹점이 받아들이고 조리가 끝날 때에 맞추어 찾는다 */
    private boolean called(Mission m) {
        if (LockerDesk.awaitingDeposit(m)) return false; // 보관함에 넣은 것을 확인한 뒤에 찾는다
        StoreOrder o = m.delivery == null ? null : m.delivery.order;
        return o == null || o.state == OrderState.ACCEPTED && !now.isBefore(o.callAt);
    }

    /** 답이 없는 가맹점과 늦어지는 배차를 알린다. */
    private void storeOrders(Mission m) {
        if (m.delivery == null || m.delivery.returning) return;
        List<StoreOrder> all = m.delivery.orders();
        for (int i = 0; i < all.size(); i++) {
            StoreOrder o = all.get(i);
            if (o.state != OrderState.REQUESTED) continue;
            if (o.simAccepts && !now.isBefore(o.askedAt.plus(SIM_ANSWER))) {
                simAnswers.add(new Answer(m.id, i));
            } else if (!o.lateNotified && !now.isBefore(o.askedAt.plus(STORE_ANSWER))) {
                o.lateNotified = true;
                dirty.add(m);
                event("storeNoAnswer", ALERT, m, null, null, m.title + ": " + o.name + "이(가) " + STORE_ANSWER.toMinutes() + "분 동안 주문에 답하지 않음. 연락 필요");
            }
        }
        StoreOrder o = m.delivery.order;
        if (o == null || o.state != OrderState.ACCEPTED || o.lateNotified || m.tasks.getFirst().agentId != null || now.isBefore(o.callAt.plus(LATE_DISPATCH))) return;
        o.lateNotified = true;
        dirty.add(m);
        tell(m, null, "배차가 늦어지고 있습니다. 로봇이 나는 대로 보냅니다");
    }

    /** 저절로 받아들일 시험 주문. 함께 받지 못하면 새 배달을 만들어야 해서 플랫폼이 처리한다 */
    public record Answer(String missionId, int no) {}

    public List<Answer> simAnswers() {
        List<Answer> out = List.copyOf(simAnswers);
        simAnswers.clear();
        return out;
    }

    private StoreOrder asked(Mission m, int no) {
        List<StoreOrder> all = m.delivery == null ? List.of() : m.delivery.orders();
        if (no < 0 || no >= all.size()) throw new IllegalArgumentException("없는 주문입니다");
        if (all.get(no).state != OrderState.REQUESTED) throw new IllegalArgumentException("이미 답했거나 취소된 주문입니다");
        return all.get(no);
    }

    /**
     * 가맹점이 주문을 받아들인다.
     *
     * @param cookMin 조리 시간(분). null이면 가맹점에 정해 둔 값
     * @return 함께 받으려던 주문인데 이미 늦어 따로 배달해야 하면 false
     */
    public boolean acceptOrder(String id, int no, Integer cookMin) {
        Mission m = active(id);
        StoreOrder o = asked(m, no);
        if (cookMin != null && (cookMin < 0 || cookMin > 180)) throw new IllegalArgumentException("조리 시간은 0분에서 180분 사이로 넣어 주세요");
        if (cookMin != null) o.cookMin = cookMin;
        o.state = OrderState.ACCEPTED;
        o.lateNotified = false;
        o.readyAt = now.plus(Duration.ofMinutes(o.cookMin));
        if (o.wantedAt != null && o.wantedAt.isAfter(o.readyAt)) o.readyAt = o.wantedAt;
        dirty.add(m);
        Delivery d = m.delivery;
        if (o != d.order) {
            if (joinRefusal(m, o) != null) {
                o.state = OrderState.CANCELLED;
                return false;
            }
            join(m, o);
            Instant at = eta(m);
            event("orderJoined", INFO, m, null, null, m.title + ": " + o.name + "이(가) 주문을 받아 함께 실음. " + hm(o.readyAt) + " 조리 끝");
            tell(m, null, o.name + "이(가) 주문을 받음. 함께 가져다드립니다" + (at == null ? "" : ". 도착 예상 " + hm(at)));
            return true;
        }
        for (Task t : m.tasks) t.steps = new ArrayList<>(t.steps.stream().map(s -> TemplateExpander.PICKUP.equals(s.contact()) ? s.until(o.readyAt) : s).toList());
        Task first = m.tasks.getFirst();
        double lead = options(fleet.candidates(m.allowedAgents, FleetRegistry.need(m, first), a -> false).agents(), o.x, o.y).stream().mapToDouble(Allocator.Option::seconds).min().orElse(o.cookMin * 60.0);
        Instant call = o.readyAt.minusSeconds((long) lead);
        o.callAt = call.isBefore(now) ? now : call;
        Instant late = o.readyAt.plus(ORDER_MARGIN);
        if (late.isAfter(d.deadline)) d.deadline = late;
        event("orderAccepted", INFO, m, null, null, m.title + ": " + o.name + "이(가) 주문을 받음. " + hm(o.readyAt) + " 조리 끝");
        tell(m, null, o.name + "이(가) 주문을 받아 준비하는 중. " + hm(call.isBefore(now) ? now.plusSeconds((long) lead) : o.readyAt) + "쯤 로봇이 싣고 출발");
        return true;
    }

    /** 가맹점이 주문을 받지 않는다. 처음 주문이면 배달을 끝내고, 함께 받을 주문이면 그 주문만 끝낸다. */
    public void rejectOrder(String id, int no, String reason) {
        Mission m = active(id);
        StoreOrder o = asked(m, no);
        o.state = OrderState.REJECTED;
        o.reason = reason == null || reason.isBlank() ? "가게 사정" : reason.strip();
        dirty.add(m);
        String why = m.title + ": " + o.name + "이(가) 주문을 받지 않음 (" + o.reason + ")";
        if (o == m.delivery.order) {
            cancel(m, "orderRejected", INFO, why);
        } else {
            event("orderRejected", INFO, m, null, null, why);
            tell(m, null, o.name + "이(가) 주문을 받지 못함. 까닭: " + o.reason + ". 하던 배달은 그대로 합니다");
        }
    }

    /** 가맹점이 답하기 전에 고객이 함께 받을 주문만 취소한다. */
    public void cancelJoined(String id, int no) {
        Mission m = active(id);
        StoreOrder o = asked(m, no);
        if (o == m.delivery.order) throw new IllegalArgumentException("처음 주문은 요청 취소를 눌러 주세요");
        o.state = OrderState.CANCELLED;
        dirty.add(m);
        event("orderCancelled", INFO, m, null, null, m.title + ": 고객이 " + o.name + " 주문을 취소함");
        tell(m, null, o.name + " 주문을 취소함. 하던 배달은 그대로 합니다");
    }

    /** 이 배달에 함께 받을 주문을 더 낼 수 있는지 */
    public static boolean canJoin(Mission m) {
        return m.delivery != null && m.delivery.order != null && m.delivery.order.state == OrderState.ACCEPTED && canChange(m, "destination")
                && m.delivery.joined.stream().filter(o -> o.state.compareTo(OrderState.ACCEPTED) <= 0).count() < MAX_JOINED;
    }

    /** 함께 실을 수 없는 까닭. 실을 수 있으면 null */
    private String joinRefusal(Mission m, StoreOrder add) {
        if (!canChange(m, "destination")) return "로봇이 이미 받는 곳에 닿았습니다";
        double kg = m.delivery.weightKg + add.weightKg + m.delivery.joined.stream().filter(o -> o != add && o.state == OrderState.ACCEPTED).mapToDouble(o -> o.weightKg).sum();
        String agent = m.tasks.getFirst().agentId;
        double max = agent != null && fleet.agent(agent).cargo() != null ? fleet.agent(agent).cargo().maxWeightKg() : Docs.num(Docs.get(config.services().get(m.serviceId), "robotDelivery", "maxWeightKg"));
        return kg > max ? "로봇의 적재함에 자리가 없습니다" : null;
    }

    /** @param refusal 함께 받을 수 없는 까닭. joined, separate: 함께 받을 때와 따로 받을 때의 도착 예상, 알 수 없으면 null */
    public record Quote(String refusal, Instant joined, Instant separate) {}

    /** 다른 가게의 물품을 이 배달에 함께 받을 때와 따로 받을 때를 견준다. */
    public Quote quote(String id, StoreOrder add) {
        Mission m = active(id);
        if (!canJoin(m)) throw new IllegalArgumentException("지금은 이 배달에 함께 받을 수 없습니다");
        Instant ready = now.plus(Duration.ofMinutes(add.cookMin));
        String refusal = joinRefusal(m, add);
        Instant joined = null;
        Agent a = m.tasks.getFirst().agentId == null ? null : fleet.agent(m.tasks.getFirst().agentId);
        VehicleState v = a == null ? null : fleet.state(a.id());
        if (refusal == null && v != null && !v.faulted()) {
            List<Step> left = new ArrayList<>();
            for (Task t : m.tasks) {
                if (t.state.isFinal()) continue;
                int go = t.lastMove(end(m));
                for (int i = t.progress; i < t.steps.size(); i++) {
                    if (i == go && t == m.goes(end(m))) left.addAll(List.of(Step.move(add.x, add.y, add.name, null, t.steps.get(i).maxSpeedKph(), null), Step.act(Step.Type.WAIT_UNTIL, null, ready, null), Step.act(Step.Type.LOAD, null, null, null)));
                    left.add(t.steps.get(i));
                    if (delivers(t.steps.get(i))) break;
                }
                if (delivers(left.getLast())) break;
            }
            joined = travel.finish(now, v.x(), v.y(), left, 0, left.size(), a);
        }
        Instant separate = null;
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        var free = options(fleet.candidates(config.assignedAgents(m.serviceId, local.toLocalDate(), local.toLocalTime()), FleetRegistry.need(m, m.tasks.getFirst()), this::busy).agents(), add.x, add.y);
        var near = free.stream().min(Comparator.comparingDouble(Allocator.Option::seconds)).orElse(null);
        if (near != null) {
            Instant there = now.plusSeconds((long) near.seconds());
            separate = travel.finish(there.isAfter(ready) ? there : ready, add.x, add.y, List.of(Step.act(Step.Type.LOAD, null, null, null), Step.move(m.delivery.destX, m.delivery.destY, "수령지", null, null, null), Step.act(Step.Type.HANDOVER, null, null, null)), 0, 3, near.agent());
        }
        return new Quote(refusal, joined, separate);
    }

    /** 다른 가게의 주문을 이 배달에 더한다. 그 가게가 받아들여야 들른다. */
    public void askJoin(String id, StoreOrder add) {
        Mission m = active(id);
        if (!canJoin(m)) throw new IllegalArgumentException("지금은 이 배달에 함께 받을 수 없습니다");
        String no = joinRefusal(m, add);
        if (no != null) throw new IllegalArgumentException(no + ". 따로 받기를 골라 주세요");
        add.contact = TemplateExpander.JOIN + (m.delivery.joined.size() + 2);
        m.delivery.joined.add(add);
        dirty.add(m);
        event("orderAsked", INFO, m, null, null, m.title + "에 함께 받을 주문: " + add.name + "의 답을 기다림 (" + add.items + ")");
        tell(m, null, add.name + "에 주문함. 받아들이면 함께 가져다드립니다");
    }

    /** 함께 받지 못한 주문을 따로 배달하게 되었음을 알린다. */
    public void moved(Mission m, StoreOrder o, Mission to) {
        dirty.add(m);
        event("orderMoved", INFO, m, null, null, m.title + ": " + o.name + " 주문은 함께 싣기에 늦어 " + to.title + "으로 따로 배달");
        tell(m, null, o.name + "이(가) 주문을 받았지만 함께 싣기에 늦어 따로 가져다드립니다");
    }

    /** 받는 곳에 가기 바로 전에 그 가게에 들러 싣게 한다. */
    private void join(Mission m, StoreOrder o) {
        Task t = m.goes(end(m));
        int i = t.lastMove(end(m));
        m.contacts.put(o.contact, Contact.of(o.name, true, "pin"));
        t.steps = new ArrayList<>(t.steps);
        t.steps.add(i, Step.act(Step.Type.LOAD, STORE_WAIT_SEC, o.readyAt, null).contact(o.contact));
        t.steps.add(i, Step.move(o.x, o.y, o.name, null, t.steps.get(i + 1).maxSpeedKph(), null));
        Task first = m.tasks.getFirst();
        if (first.maxWeightKg != null) first.maxWeightKg += o.weightKg;
        Instant late = o.readyAt.plus(ORDER_MARGIN);
        if (late.isAfter(m.delivery.deadline)) m.delivery.deadline = late;
        m.request().soonNotified = false;
        if (t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED) newOrder(t);
    }

    // ---------- 장애 처리 ----------

    /** 이 차량이 지금 맡은 임무. 없으면 null */
    Mission missionOf(String agentId) {
        Mission driver = loads.on(agentId).stream().filter(m -> Loads.active(m) != null).findFirst().orElse(null);
        if (driver != null) return driver;
        return missions.values().stream().filter(m -> !m.state.isFinal()).filter(m -> agentId.equals(m.disposeFor) || m.delivery != null && agentId.equals(m.delivery.transferFrom) || m.call != null && agentId.equals(m.call.strandedIn)
                || m.tasks.stream().anyMatch(t -> agentId.equals(t.agentId) && !t.state.isFinal())).findFirst().orElse(null);
    }

    /** 차량이 하고 있다고 보고한 단계. 모르면 null */
    Step stepOf(VehicleState s) {
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) if (s.agentId().equals(t.agentId) && t.orderId != null && t.orderId.equals(s.orderId()) && s.stepIndex() < t.steps.size()) return t.steps.get(s.stepIndex());
        }
        return null;
    }

    boolean settled(String missionId) {
        Mission m = missions.get(missionId);
        return m == null || m.state.isFinal() || m.request().result != null;
    }

    /** 이 고장 난 차량에서 다른 차량으로 옮겨 실을 화물이 남았는지 */
    boolean transferring(String agentId) {
        return missions.values().stream().anyMatch(m -> !m.state.isFinal() && m.delivery != null && agentId.equals(m.delivery.transferFrom));
    }

    /** 이 차량이 고장 나 화물을 어떻게 할지 정해야 하는 임무. PBV에는 여러 배송이 함께 실려 있을 수 있다 */
    public List<Mission> stuckIn(String agentId) {
        return missions.values().stream().filter(m -> !m.state.isFinal() && agentId.equals(m.disposeFor)).toList();
    }

    /** 인계 중에 생긴 문제가 풀렸는지 */
    boolean contactSettled(String missionId, String key, String type) {
        Mission m = missionId == null ? null : missions.get(missionId);
        Contact c = m == null || m.state.isFinal() || key == null ? null : m.contacts.get(key);
        if (c == null) return true;
        return switch (type) {
            case "doorNotOpened" -> c.phase.compareTo(Phase.OPENING) > 0;
            case "handoverSlow" -> c.phase.compareTo(Phase.OPEN) > 0;
            case "handoverMismatch" -> c.phase.compareTo(Phase.DECLARED) > 0;
            default -> c.phase == Phase.DONE;
        };
    }

    void resumeAgent(String agentId) {
        Mission m = missionOf(agentId);
        if (m == null || !m.held) link.command(agentId, VehicleLink.Command.RESUME);
    }

    /** 이 차량에 화물이나 화물을 실은 로봇이 있어, 고장 나면 다른 차량이 바로 대신할 수 없는지 */
    private static boolean keepsCargo(Mission m, String agentId) {
        if (m.delivery == null || m.delivery.result != null) return false;
        return m.relay != null ? engaged(m, agentId) : m.delivery.loaded;
    }

    /**
     * 관제 관리자나 현장요원의 조치.
     *
     * @param text 출동할 현장요원의 이름이나 조치 내용
     */
    public void intervene(int no, String action, String text) {
        Incident i = incidents.find(no);
        List<Mission> stuck = stuckIn(i.agentId);
        Mission m = stuck.isEmpty() ? missionOf(i.agentId) : stuck.getFirst();
        switch (action) {
            case "stop" -> incidents.stop(i);
            case "restart" -> incidents.restart(i);
            case "dispatch" -> incidents.dispatch(i, text);
            case "resolve" -> incidents.resolve(i);
            case "done" -> incidents.workDone(i, true, text);
            case "exclude" -> incidents.workDone(i, false, text);
            case "run-continue", "run-cancel", "run-replace" -> dispose(i, Disposition.valueOf(action.substring(4).toUpperCase(java.util.Locale.ROOT)));
            case "stay", "leave" -> {
                if (m == null || m.call != null && !m.call.onboard && !m.call.stranded || m.delivery != null) throw new IllegalArgumentException("차 안에 안내할 승객이 없습니다");
                String what = action.equals("stay") ? "차 안에서 기다려 주세요" : "안전한 곳으로 내려 주세요";
                if (m.call != null) {
                    share(m, "승객에게 안전 안내: " + what);
                    tell(m, null, "안전 안내: " + what);
                }
                else {
                    event("notice", INFO, m, null, i.agentId, "승객 알림: 안전 안내: " + what);
                    RunStatus s = currentRun(i.agentId);
                    if (s != null) runNotices.add(new RunNotice(s.trip.key, true, "안전 안내: " + what));
                }
            }
            case "settle" -> settle(i);
            case "return" -> {
                cargoIn(m, i);
                for (Mission o : stuck) {
                    o.returnWhenRepaired = true;
                    dirty.add(o);
                }
                incidents.event(i, "returnPlanned", INFO, titles(stuck) + ": " + i.agentId + "를 고치면 화물을 되가져가기로 함");
            }
            case "collect" -> {
                cargoIn(m, i);
                incidents.atSite(i);
                i.collecting = m.id;
                incidents.save(i);
                incidents.event(i, "collectAsked", INFO, titles(stuck) + ": " + i.worker + "에게 " + i.agentId + "의 화물을 회수하라고 지시함");
            }
            case "taken" -> {
                if (i.collecting == null) throw new IllegalArgumentException("회수를 지시한 화물이 없습니다");
                String worker = i.worker;
                i.collecting = null;
                incidents.save(i);
                for (Mission o : stuck) collected(o, worker, i.agentId);
            }
            case "transfer" -> {
                cargoIn(m, i);
                incidents.atSite(i);
                if (m.relay != null || stuck.stream().allMatch(o -> o.delivery.returning)) throw new IllegalArgumentException("이 화물은 다른 로봇으로 옮겨 실을 수 없습니다. 고치거나 현장에서 회수해 주세요");
                for (Mission o : stuck) if (!o.delivery.returning) transfer(o, i);
            }
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    private static void cargoIn(Mission m, Incident i) {
        if (m == null || !i.agentId.equals(m.disposeFor)) throw new IllegalArgumentException("이 차량에 어떻게 할지 정할 화물이 없습니다");
        if (i.collecting != null) throw new IllegalArgumentException("이미 현장에서 회수하기로 했습니다");
    }

    private static String titles(List<Mission> list) {
        return String.join(", ", list.stream().map(m -> m.title).toList());
    }

    /**
     * 현장요원이 고장 난 차량에서 화물을 꺼냄. 배송은 여기서 끝난다.
     *
     * @param from 화물을 꺼낸 고장 난 차량. 노선 운행편에 실었던 화물이면 null */
    void collected(Mission m, String worker, String from) {
        m.delivery.result = Result.RECOVERED;
        m.delivery.finishedAt = now;
        m.disposeFor = null;
        m.rules.clear();
        if (m.relay != null) {
            m.relay.holder = m.relay.ridingIn = null;
            m.relay.heldAt = from == null ? worker : "현장요원 " + worker;
        }
        Set<String> agents = agentsOf(m);
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        dirty.add(m);
        event("parcelRecovered", WARN, m, null, from, m.title + ": " + worker + "이 " + (from == null ? "" : from + "에서 ") + "화물을 회수함");
        tell(m, null, (from == null ? "" : "차량이 고장 나 ") + "현장요원이 화물을 회수함. 어떻게 돌려드릴지 연락드립니다");
        for (String a : agents) {
            halt(m, a);
            VehicleState v = fleet.state(a);
            if (v != null && !v.faulted()) sendHome(a);
        }
    }

    /** 새 로봇을 고장 난 곳으로 보내 현장요원이 화물을 옮겨 싣게 한다. */
    private void transfer(Mission m, Incident i) {
        Task t = m.tasks.stream().filter(o -> i.agentId.equals(o.agentId) && !o.state.isFinal()).findFirst().orElseThrow();
        m.disposeFor = null;
        m.delivery.loaded = false;
        m.delivery.transferFrom = i.agentId;
        i.transferring = m.id;
        incidents.save(i);
        RuleRun r = new RuleRun();
        r.event = "agentFailure";
        r.taskId = t.id;
        r.agentId = i.agentId;
        r.next = m.exceptions.getOrDefault(r.event, List.of()).size();
        r.reassignUntil = now.plus(GIVE_UP);
        m.rules.add(r);
        dirty.add(m);
        event("transferPlanned", INFO, m, t, i.agentId, m.title + ": " + i.agentId + "의 화물을 옮겨 실을 로봇을 찾는 중 (최대 " + GIVE_UP.toMinutes() + "분)");
        retryReassign(m, r);
    }

    /** 배송의 앞부분을 고장 난 로봇에게 가서 화물을 넘겨받는 일로 바꾼다. */
    private void meetBroken(Mission m, Task first, VehicleState broken) {
        Task load = m.tasks.stream().filter(t -> t.steps.stream().anyMatch(s -> s.type() == Step.Type.LOAD)).findFirst().orElseThrow();
        first.title = wording(m, "고장 난 로봇에게 이동");
        first.steps = new ArrayList<>(List.of(Step.move(broken.x(), broken.y(), "고장 난 곳", null, first.steps.getFirst().maxSpeedKph(), null)));
        load.title = "현장요원이 화물을 옮겨 실음";
        load.steps = new ArrayList<>(List.of(Step.act(Step.Type.LOAD, RETURN_WAIT_SEC, null, null).contact(TemplateExpander.TRANSFER)));
        m.contacts.put(TemplateExpander.TRANSFER, Contact.of("현장요원", true, "pin"));
    }

    /** 인계나 문 닫힘을 사람이 확인해, 장치가 알려 주지 않아도 끝난 것으로 한다. */
    private void settle(Incident i) {
        Mission m = i.missionId == null || i.contact == null ? null : missions.get(i.missionId);
        Task t = m == null ? null : m.tasks.stream().filter(o -> o.state == TaskState.RUNNING && o.progress < o.steps.size() && i.contact.equals(o.steps.get(o.progress).contact())).findFirst().orElse(null);
        Contact c = t == null ? null : m.contacts.get(i.contact);
        if (c == null) throw new IllegalArgumentException("확인할 인계가 없습니다");
        if (c.phase == Phase.OPEN || c.phase == Phase.DECLARED) {
            c.declaredBy = "조치 결과";
            c.observed = null;
            confirm(m, t, t.steps.get(t.progress), c);
        } else if (c.phase == Phase.CONFIRMED) {
            event("doorSettled", INFO, m, t, t.agentId, m.title + ": " + door(m) + "이 닫힌 것을 사람이 확인함");
            Step s = t.steps.get(t.progress++);
            stepDone(m, t, s);
            if (t.progress < t.steps.size()) {
                newOrder(t);
            } else {
                link.command(t.agentId, VehicleLink.Command.CANCEL_ORDER);
                finish(t, TaskState.COMPLETED);
            }
        } else {
            throw new IllegalArgumentException("아직 문을 열지 않은 인계는 확정할 수 없습니다");
        }
        if (i.stopAskedAt != null) incidents.resolve(i);
    }

    /** 보관함에서 풀리지 않은 인계를 사람이 확인해 끝낸다. */
    public void settleLocker(String id) {
        Mission m = active(id);
        dirty.add(m);
        desk.settle(m, now);
        derive(m);
    }

    /** 노선 운행편에 실으려던 물품이 어디 있는지 확인해, 이어서 할 일을 정한다. */
    public void settleRide(String id, String where) {
        Mission m = active(id);
        if (m.relay == null) throw new IllegalArgumentException("연계 배송이 아닙니다");
        rides.settle(m, where, config, now);
        derive(m);
    }

    /** 노선 운행편에 싣고 내리는 현장요원이 마쳤다고 알린다. 차량이 감지한 것과 맞는지는 다음 보고 때 대조한다. */
    public void declareByStaff(String id) {
        Mission m = active(id);
        Contact c = staffWork(m);
        if (c == null) throw new IllegalArgumentException("지금 싣거나 꺼낼 물품이 없습니다");
        declare(m, c, "현장요원 확인");
    }

    /** 정류장에 선 운행편에서 현장요원이 하고 있는 일. 없으면 null */
    public static Contact staffWork(Mission m) {
        return m.relay == null || m.relay.ride == null ? null : m.tasks.stream().filter(t -> t.ride).map(t -> m.contacts.get("hub-" + t.id)).filter(c -> c != null && c.phase == Phase.OPEN).findFirst().orElse(null);
    }

    /** 고장 난 차량의 승객이 어떻게 할지 고른다. */
    public void chooseByPassenger(String missionId, Mission.Choice choice) {
        Mission m = active(missionId);
        if (m.call == null || !m.call.stranded) throw new IllegalArgumentException("지금은 고를 것이 없습니다");
        if (m.call.choice == Mission.Choice.REASSIGN) throw new IllegalArgumentException("이미 다른 차량을 보내고 있습니다");
        m.call.choice = choice;
        dirty.add(m);
        event("passengerChose", INFO, m, null, m.call.strandedIn, m.title + ": 승객이 " + switch (choice) {
            case CONTINUE -> "고칠 때까지 기다리기로 함";
            case REASSIGN -> "다른 차량으로 갈아타기로 함";
            case ALIGHT -> "여기서 내리기로 함";
        });
        if (choice == Mission.Choice.CONTINUE) share(m, "차량이 고장 나 고칠 때까지 차 안에서 기다립니다");
        if (choice == Mission.Choice.CONTINUE) tell(m, null, "고치면 그대로 갑니다. 기다리는 동안 다시 고를 수 있습니다");
        if (choice == Mission.Choice.ALIGHT) alightHere(m);
    }

    private void passengersChoose(Mission m) {
        Call c = m.call;
        if (c == null || !c.stranded || m.state.isFinal()) return;
        if (c.choice == null && !now.isBefore(c.chooseBy)) {
            c.choice = Mission.Choice.REASSIGN;
            dirty.add(m);
            event("passengerSilent", INFO, m, null, c.strandedIn, m.title + ": 승객이 고르지 않아 다른 차량을 보냄");
        }
        for (RuleRun r : m.rules) if (r.reassignUntil != null && c.choice != Mission.Choice.REASSIGN) r.reassignUntil = now.plus(GIVE_UP); // 고른 때부터 센다
    }

    /** 승객이 고장 난 곳에서 내림. 최대 권한으로 문을 열고 운행을 끝낸다. */
    private void alightHere(Mission m) {
        Call c = m.call;
        String agent = c.strandedIn;
        link.command(agent, VehicleLink.Command.OPEN);
        c.stranded = false;
        c.strandedIn = null;
        c.result = Result.ALIGHTED;
        c.finishedAt = now;
        m.rules.clear();
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        link.command(agent, VehicleLink.Command.CANCEL_ORDER);
        event("alightedEarly", WARN, m, null, agent, m.title + ": 최대 권한으로 " + agent + "의 문을 열어 승객이 고장 난 곳에서 내림. 가까운 승차점 안내 필요");
        share(m, "차량이 고장 나 그 자리에서 내립니다");
        share(m, "하차 완료");
        tell(m, null, "문을 엽니다. 살펴 내려 주세요. 끝내지 못한 운행의 요금은 따로 알려 드립니다");
    }

    /** 고친 차량: 맡은 일이 있으면 하던 단계부터 잇고, 없으면 거점으로 보낸다. */
    public void repaired(String agentId) {
        boolean any = false;
        for (Mission m : List.copyOf(missions.values())) {
            if (m.state.isFinal() || m.delivery != null && agentId.equals(m.delivery.transferFrom)) continue; // 화물은 다른 로봇이 맡는다
            for (Task t : m.tasks) {
                if (!agentId.equals(t.agentId) || t.state.isFinal() || incidents.collecting(m.id)) continue;
                m.rules.removeIf(r -> "agentFailure".equals(r.event) && agentId.equals(r.agentId));
                if (m.call != null && agentId.equals(m.call.strandedIn)) { // 승객이 탄 채로 고쳐짐
                    m.call.stranded = false;
                    m.call.strandedIn = null;
                    m.call.onboard = true;
                }
                m.disposeFor = null;
                if (!m.held) link.command(agentId, VehicleLink.Command.RESUME);
                if (m.returnWhenRepaired) {
                    m.returnWhenRepaired = false;
                    takeBack(m, agentId, "parcelReturn", WARN, agentId + "를 고침");
                    any = true;
                    break;
                }
                event("agentRecovered", INFO, m, t, agentId, agentId + "가 하던 일을 이어서 함");
                if (m.held) link.command(agentId, VehicleLink.Command.HOLD);
                derive(m);
                dirty.add(m);
                any = true;
                break;
            }
        }
        if (!any) sendHome(agentId);
    }

    /** 아직 차량을 정하지 않은 임무를 거둬들인다. 새 설정으로 다시 만들기 위해서다. */
    public void withdrawPlanned() {
        for (Mission m : List.copyOf(missions.values())) {
            if (m.state != State.PLANNED || m.request() != null || m.extra) continue; // 요청은 이미 받은 것이므로 거두지 않는다
            withdraw(m, "새 설정으로 다시 계획하기 위해 거둬들임");
        }
    }

    private void withdraw(Mission m, String why) {
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        m.trips.forEach(t -> t.state = TripState.CANCELLED);
        m.withdrawn = true;
        event("missionWithdrawn", INFO, m, null, null, why);
        m.state = State.CANCELLED;
        dirty.add(m);
        missions.remove(m.id);
    }

    /**
     * 서비스를 중지할 때: 아직 떠나지 않은 회차를 내려놓는다. 이미 떠난 회차는 종점까지 가고 차량은 거점으로 돌아간다.
     * 이미 받은 호출과 배송은 약속한 것이므로 끝까지 한다. 내려놓은 회차 수를 돌려준다.
     */
    public int release(String serviceId) {
        int left = 0;
        for (Mission m : List.copyOf(missions.values())) {
            if (!m.serviceId.equals(serviceId) || m.state.isFinal() || m.request() != null) continue;
            left += (int) m.trips.stream().filter(x -> x.state == TripState.PLANNED).count();
            if (m.trips.stream().allMatch(x -> x.state == TripState.PLANNED || x.state == TripState.CANCELLED)) {
                Set<String> agents = agentsOf(m);
                withdraw(m, "서비스를 중지해 거둬들임");
                for (String a : agents) {
                    link.command(a, VehicleLink.Command.CANCEL_ORDER);
                    if (!fleet.state(a).faulted()) sendHome(a);
                }
                continue;
            }
            m.released = true;
            for (Task t : m.tasks) {
                if (t.state.isFinal()) continue;
                if (t.state == TaskState.WAITING) { // 떠나지 않은 차량 자리, 또는 거점으로 돌아가는 일. 돌아가는 일은 derive가 새 임무를 받을 수 있는 채로 시킨다
                    finish(t, TaskState.COMPLETED);
                    continue;
                }
                List<Step> steps = new ArrayList<>(t.steps.subList(0, t.progress));
                boolean open = false; // 다음 회차를 기다리며 문을 열어 두었는지
                for (int i = 0; i < t.steps.size(); i++) {
                    Step s = t.steps.get(i);
                    boolean dropped = s.trip() != null && m.trip(s.trip()).state == TripState.PLANNED;
                    if (i < t.progress) {
                        if (s.type() == Step.Type.OPEN_DOOR) open = dropped;
                        if (s.type() == Step.Type.CLOSE_DOOR) open = false;
                    } else if (!dropped) steps.add(s);
                    else if (open && s.type() == Step.Type.CLOSE_DOOR) {
                        steps.add(s.withMark(null));
                        open = false;
                    }
                }
                if (steps.size() == t.steps.size()) continue;
                t.steps = steps;
                newOrder(t);
            }
            for (Trip x : m.trips) {
                if (x.state != TripState.PLANNED) continue;
                x.state = TripState.CANCELLED;
                x.released = true;
            }
            dirty.add(m);
            derive(m);
        }
        return left;
    }

    /** 임무 없이 거점으로 보낸다. 가는 길에 새 임무를 받으면 그 임무를 먼저 한다. */
    public void sendHome(String agentId) {
        Agent a = fleet.agent(agentId);
        if (a == null || busy(agentId)) return;
        goHome(a);
    }

    private void goHome(Agent a) {
        String agentId = a.id();
        freed.remove(agentId);
        link.send(new Order("home-" + agentId + "-" + now.getEpochSecond() + "-" + ++homeSeq, agentId, List.of(Step.home(null).at(a.homeX(), a.homeY())), 0));
        events.add("returnHome", INFO, null, null, agentId, agentId + " 거점으로 복귀");
    }

    // ---------- 한 번의 처리 ----------

    public void tick(Instant t) {
        now = t;
        bayPlan = null;
        loads.clock(t);
        dispatched.clear();
        incidents.tick(t);
        forms();
        turns = Turns.order(missions.values(), now);
        for (Mission m : turns) {
            if (m.state.isFinal()) continue;
            progress(m);
            cancelDeferred(m);
            if (m.state.isFinal()) continue;
            faults(m);
            passengersChoose(m);
            storeOrders(m);
            desk.tick(m, config, now);
            if (m.relay != null && m.relay.ride != null) rides.tick(m, config, now);
            if (m.state.isFinal()) continue;
            for (RuleRun r : List.copyOf(m.rules)) if (r.reassignUntil != null) retryReassign(m, r);
            if (!m.held) {
                assign(m);
                depart(m);
                risk(m);
                soon(m);
            }
            derive(m);
        }
        revise();
        // 맡은 일을 마친 차량은 임무가 끝나기를 기다리지 않는다. 이어서 할 일이 없으면 거점으로 가고, 가는 길에도 새 일을 받는다
        for (String a : List.copyOf(freed)) if (fleet.agent(a) != null && !fleet.state(a).faulted() && !engaged(a)) goHome(fleet.agent(a));
        freed.clear();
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
                Step done = t.steps.get(t.progress);
                t.progress++;
                dirty.add(m);
                stepDone(m, t, done);
            }
            if (t.progress < t.steps.size() && s.contact() != null && s.contact().key().equals(t.steps.get(t.progress).contact())) meet(m, t, t.steps.get(t.progress), s.contact());
            if (!t.state.isFinal() && t.progress >= t.steps.size()) {
                finish(t, TaskState.COMPLETED);
                event("taskCompleted", INFO, m, t, t.agentId, t.agentId + " " + t.title + " 완료");
            }
        }
    }

    // ---------- 사람과의 인계 ----------

    /** 차량이 보고한 접점의 일을 차례로 처리한다: 사람 확인 → 개방 명령 → 선언 → 실증 대조 → 인계 확정 → 폐쇄 명령. 다 닫히면 단계가 끝나 차량이 떠난다. */
    private void meet(Mission m, Task t, Step step, VehicleState.Contact r) {
        Contact c = m.contacts.get(step.contact());
        if (c == null) return;
        if (c.device) {
            desk.dock(m, t, step, c, r, now);
            return;
        }
        String at = m.title + ": " + c.who;
        if (c.phase == Phase.WAITING) {
            c.arrivedAt = now;
            phase(m, c, Phase.ARRIVED);
            if (c.waitUntil == null && step.seconds() != null) {
                // 탈 때의 여유 시간은 호출을 받을 때 이미 더했다
                long sec = step.seconds() + (step.type() == Step.Type.LET_OFF ? extra(m).toSeconds() : 0);
                c.waitMin = (int) (sec / 60);
                c.waitUntil = (step.until() != null && step.until().isAfter(now) ? step.until() : now).plusSeconds(sec);
            }
            if (c.waitUntil != null) link.waitUntil(t.agentId, c.waitUntil);
        }
        if (r.wrong() > c.wrong) {
            c.wrong = r.wrong();
            dirty.add(m);
            event("authFailed", c.wrong == WRONG_CODES ? ALERT : WARN, m, t, t.agentId, at + "의 코드가 맞지 않음 (" + c.wrong + "번째)" + (c.wrong == WRONG_CODES ? ". 확인 필요" : ""));
        }
        if (c.phase == Phase.ARRIVED && (r.authenticated() || c.approved)) {
            phase(m, c, Phase.OPENING);
            event("authenticated", INFO, m, t, t.agentId, at + " 확인, " + door(m) + " 개방 명령");
            link.command(t.agentId, VehicleLink.Command.OPEN);
        }
        if (c.phase == Phase.ARRIVED && c.waitUntil != null && !now.isBefore(c.waitUntil)) {
            overdue(m, t, step, c);
            return;
        }
        if (c.phase == Phase.OPENING && r.open()) {
            c.openedAt = now;
            phase(m, c, Phase.OPEN);
        }
        if (c.phase == Phase.OPEN && r.declaredBy() != null) declare(m, c, r.declaredBy());
        if (c.phase == Phase.OPEN) unsettled(m, t, c, c.openedAt.plus(extra(m)), SLOW_HANDS, "handoverSlow", at + "이 마쳤다고 알리지 않음", "다 마쳤으면 차량의 단추나 이 화면에서 알려 주세요");
        if (c.phase == Phase.DECLARED) {
            c.observed = r.observed();
            if (!Boolean.FALSE.equals(c.observed)) confirm(m, t, step, c); // 감지할 장치가 없으면 선언으로 확정한다
            else unsettled(m, t, c, c.declaredAt, SETTLE, "handoverMismatch", at + "이 마쳤다고 알렸지만 " + (m.call != null ? "차량" : "적재함") + "에서 감지한 것과 맞지 않음",
                    m.call != null ? "아직 " + (step.type() == Step.Type.LET_OFF ? "내리지" : "타지") + " 않은 것으로 보입니다. 확인해 주세요" : "화물이 아직 옮겨지지 않은 것으로 보입니다. 적재함을 확인해 주세요");
        }
        if (c.phase != Phase.CONFIRMED) return;
        if (c.closingAt == null) {
            c.closingAt = now;
            c.told = c.escalated = false;
            dirty.add(m);
            link.command(t.agentId, VehicleLink.Command.CLOSE);
        } else if (!r.closed()) {
            unsettled(m, t, c, c.closingAt, CLOSING, "doorNotClosed", at + "을 만난 뒤 " + door(m) + "이 닫히지 않음", door(m) + "이 덜 닫혔습니다. 다시 닫아 주세요");
        }
    }

    /** 교통약자가 타고 내릴 때 더 두는 시간 */
    private static Duration extra(Mission m) {
        return m.call == null || m.call.assist == null ? Duration.ZERO : Duration.ofMinutes(Mission.Assist.EXTRA_MIN);
    }

    private static String door(Mission m) {
        return m.call != null ? "차량 문" : "적재함";
    }

    void phase(Mission m, Contact c, Phase p) {
        c.phase = p;
        dirty.add(m);
    }

    void declare(Mission m, Contact c, String by) {
        c.declaredBy = by;
        c.declaredAt = now;
        c.told = c.escalated = false;
        phase(m, c, Phase.DECLARED);
    }

    /** 고객이 화면에서 다 옮겼거나 타고 내렸다고 알린다. 장치가 감지한 것과 맞는지는 다음 보고 때 대조한다. */
    public void declareByCustomer(String missionId, String key) {
        Mission m = active(missionId);
        Contact c = m.contacts.get(key);
        if (c == null || c.staff) throw new IllegalArgumentException("없는 접점: " + key);
        if (c.phase == Phase.OPEN) declare(m, c, "고객 화면");
        else if (c.phase.compareTo(Phase.OPEN) < 0) throw new IllegalArgumentException("먼저 차량에서 코드를 확인하고 문이 열린 뒤에 눌러 주세요");
    }

    /** 접점의 문제가 grace 안에 풀리지 않으면 그 사람에게, 그래도 풀리지 않으면 운영자에게 알린다. */
    void unsettled(Mission m, Task t, Contact c, Instant since, Duration grace, String type, String what, String ask) {
        if (!c.told && !now.isBefore(since.plus(grace))) {
            c.told = true;
            event(type, WARN, m, t, t.agentId, what);
            if (!c.staff) tell(m, t, ask);
        }
        if (c.escalated || now.isBefore(since.plus(UNSETTLED))) return;
        c.escalated = true;
        dirty.add(m);
        incidents.report(t.agentId, type, what, t.steps.get(t.progress).contact(), null);
        event(type, ALERT, m, t, t.agentId, what + ". " + UNSETTLED.toMinutes() + "분이 지나도 풀리지 않아 확인 필요");
    }

    /** 선언과 실증이 맞으므로 화물이나 승객을 맡은 쪽이 바뀐다. 고객에게는 문이 닫힌 뒤에 알린다. */
    void confirm(Mission m, Task t, Step step, Contact c) {
        c.confirmedAt = now;
        phase(m, c, Phase.CONFIRMED);
        event("handoverConfirmed", INFO, m, t, t.agentId, m.title + ": " + c.who + " 인계 확정 (" + c.declaredBy + (c.observed == null ? ", 감지 장치 없음)" : ", 감지됨)"));
        if (step.contact().startsWith(TemplateExpander.VIA)) {
            event("viaDone", INFO, m, t, t.agentId, m.title + ": 경유지에서 타고 내리기를 마침");
            return;
        }
        closing = c;
        if (m.delivery != null && TemplateExpander.TRANSFER.equals(step.contact())) m.delivery.transferFrom = null;
        if (m.call != null) passengersDone(m, t);
        else cargoDone(m, t, step);
        closing = null;
    }

    /** 접점의 문이 닫혔다. 미뤄 둔 알림을 보낸다. */
    void leaveContact(Mission m, Task t, Contact c) {
        c.doneAt = now;
        phase(m, c, Phase.DONE);
        flush(m, t, c);
    }

    private void flush(Mission m, Task t, Contact c) {
        if (c.notice == null) return;
        String text = c.notice;
        c.notice = null;
        dirty.add(m);
        tell(m, t, text);
    }

    /** 기다리는 시간이 다 됐다. 가고 있다고 답한 사람은 더 기다리고, 아니면 나타나지 않은 것으로 끝낸다. 직원은 운영자가 찾는다. */
    private void overdue(Mission m, Task t, Step step, Contact c) {
        if (step.contact().startsWith(TemplateExpander.VIA)) { // 아무도 문을 열지 않으면 들르지 않은 것으로 하고 간다
            phase(m, c, Phase.DONE);
            t.progress++;
            event("viaSkipped", INFO, m, t, t.agentId, m.title + ": 경유지에서 " + c.waitMin + "분 동안 문을 열지 않아 그대로 감");
            tell(m, t, "경유지에서 문을 열지 않아 내릴 곳으로 갑니다");
            newOrder(t);
        } else if (c.staff || step.type() == Step.Type.UNLOAD || step.type() == Step.Type.LET_OFF) {
            if (c.escalated) return;
            c.escalated = true;
            dirty.add(m);
            event("noAnswer", ALERT, m, t, t.agentId, m.title + ": " + c.who + "이 " + c.waitMin + "분 동안 나오지 않음. 연락 필요");
        } else if (c.comingAt != null && c.extended < waiting.extendTimes()) {
            extend(m, t, c, "가고 있다고 답해");
        } else if (step.type() == Step.Type.HANDOVER) {
            t.progress++;
            returnParcel(m, t);
        } else {
            noShow(m, t, c);
        }
    }

    private void extend(Mission m, Task t, Contact c, String why) {
        c.extended++;
        c.waitMin += waiting.extendMin();
        c.waitUntil = (c.waitUntil.isAfter(now) ? c.waitUntil : now).plus(Duration.ofMinutes(waiting.extendMin()));
        c.escalated = false;
        dirty.add(m);
        link.waitUntil(t.agentId, c.waitUntil);
        event("waitExtended", INFO, m, t, t.agentId, m.title + ": " + c.who + "이 " + why + " " + hm(c.waitUntil) + "까지 더 기다림");
        if (!c.staff) tell(m, t, hm(c.waitUntil) + "까지 더 기다립니다");
    }

    /** 운영자가 지금 사람을 기다리는 차량의 대기 시간을 늘린다. */
    public void extendWait(String id) {
        Mission m = active(id);
        for (Task t : m.tasks) {
            if (t.state != TaskState.RUNNING || t.progress >= t.steps.size()) continue;
            Contact c = t.steps.get(t.progress).contact() == null ? null : m.contacts.get(t.steps.get(t.progress).contact());
            if (c == null || c.phase != Phase.ARRIVED || c.waitUntil == null) continue;
            extend(m, t, c, "운영자의 뜻으로");
            return;
        }
        throw new IllegalArgumentException("사람을 기다리고 있는 차량이 없습니다");
    }

    /** 기다리는 사람이 가고 있다고 답한다. 시간이 다 됐을 때 더 기다릴지 정하는 데 쓴다. */
    public void comingByCustomer(String missionId, String key) {
        Mission m = active(missionId);
        Contact c = m.contacts.get(key);
        if (c == null || c.staff) throw new IllegalArgumentException("없는 접점: " + key);
        if (c.phase != Phase.ARRIVED) throw new IllegalArgumentException("지금은 차량이 기다리고 있지 않습니다");
        if (c.comingAt != null) return;
        c.comingAt = now;
        dirty.add(m);
        event("customerComing", INFO, m, null, null, m.title + ": " + c.who + "이 가고 있다고 답함");
    }

    /** 승객이나 보내는 사람이 나타나지 않아 임무를 끝낸다. 차량은 바로 다음 일을 받을 수 있다. */
    private void noShow(Mission m, Task t, Contact c) {
        m.request().result = Result.NO_SHOW;
        m.request().finishedAt = now;
        t.progress = t.steps.size();
        finish(t, TaskState.COMPLETED);
        Set<String> agents = agentsOf(m);
        m.tasks = new ArrayList<>(m.tasks.stream().filter(o -> o == t || o.state != TaskState.WAITING).toList()); // 남은 일은 없어진다
        for (Task o : m.tasks) if (!o.state.isFinal()) finish(o, TaskState.COMPLETED);
        event(m.call != null ? "passengerNoShow" : "senderNoShow", WARN, m, t, t.agentId, m.title + ": " + (m.call != null ? "승객이 " : "보내는 분이 ") + c.waitMin + "분 동안 나타나지 않아 " + (m.call != null ? "미탑승으로" : "싣지 않고") + " 끝냄");
        share(m, c.waitMin + "분 동안 기다렸지만 타지 않아 차량이 떠남");
        tell(m, t, c.waitMin + "분 동안 기다렸지만 " + (m.call != null ? "타지 않아 " : "화물을 받지 못해 ") + t.agentId + "가 떠남. 필요하면 다시 " + (m.call != null ? "불러" : "요청해") + " 주세요");
        agents.add(t.agentId);
        for (String a : agents) {
            halt(m, a);
            VehicleState s = fleet.state(a);
            if (m.call == null && s != null && !s.faulted()) sendHome(a); // 호출을 마친 차량은 임무를 끝낼 때 보낸다
        }
    }

    /** 탑승지에 선 차량이 승객을 언제까지 기다리는지 */
    private static Instant waitsUntil(Mission m) {
        Call c = m.call;
        Contact at = m.contacts.get(TemplateExpander.BOARDING);
        return at != null && at.waitUntil != null ? at.waitUntil : (c.arrivedAt.isAfter(c.deadline) ? c.arrivedAt : c.deadline).plusSeconds(c.boardingWaitMin * 60L);
    }

    /** 수령인이 없으면 픽업지로 되돌리는 단계를 이어 붙인다 (템플릿의 onNoRecipient: returnToPickup). */
    private void returnParcel(Mission m, Task t) {
        m.delivery.noShow = true;
        String to = bringBack(m, t);
        event("noRecipient", WARN, m, t, t.agentId, m.title + ": 수령인이 나오지 않아 " + to + "(으)로 반송함");
        tell(m, t, "수령인이 없어 " + m.title + " 화물을 " + (m.delivery.returnToBase ? "로봇 거점에 보관함" : "반송함"));
        again(m, t);
    }

    /** 화물을 보낸 곳이나 거점에 돌려주는 단계를 t에 붙이고, 돌려줄 곳의 이름을 돌려준다. */
    private String bringBack(Mission m, Task t) {
        Delivery d = m.delivery;
        d.returning = true;
        if (d.to != null) d.to.release();
        t.steps = new ArrayList<>(t.steps);
        Agent a = fleet.agent(t.agentId);
        Double kph = m.tasks.stream().filter(o -> o.slot == t.slot).flatMap(o -> o.steps.stream()).filter(s -> s.type() == Step.Type.MOVE).findFirst().map(Step::maxSpeedKph).orElse(null);
        d.back = d.returnToBase ? null : desk.backTo(m, now, config, lockers());
        if (d.back != null) {
            t.steps.add(Step.move(d.back.x, d.back.y, d.back.name, null, kph, null));
            t.steps.add(Step.act(Step.Type.DROP, null, null, null).contact(Lockers.FROM_ROBOT));
            m.contacts.put(Lockers.FROM_ROBOT, Contact.device());
            t.title = "보낸 보관함으로 되가져가기";
            return d.back.name;
        }
        if (d.from != null) d.returnToBase = true; // 보낸 보관함에 빈 칸이 없음
        t.steps.add(d.returnToBase ? Step.home(kph).at(a.homeX(), a.homeY()) : Step.move(d.pickupX, d.pickupY, d.pickupName, null, kph, null));
        m.contacts.put(TemplateExpander.RETURN, Contact.of(d.returnToBase ? d.pbv ? "차고지 직원" : "거점 직원" : d.order != null ? d.order.name : "보내는 분", d.returnToBase || d.order != null, "pin"));
        t.steps.add(Step.act(Step.Type.UNLOAD, RETURN_WAIT_SEC, null, null).contact(TemplateExpander.RETURN));
        t.title = d.returnToBase ? wording(m, "로봇 거점으로 되가져가기") : "픽업지로 반송";
        return d.returnToBase ? "로봇 거점" : d.pickupName;
    }

    private void cargoDone(Mission m, Task t, Step s) {
        Delivery d = m.delivery;
        if (m.relay != null && relayed(m, t, s)) return;
        StoreOrder order = d.orders().stream().filter(o -> o.contact.equals(s.contact())).findFirst().orElse(null);
        if (s.type() == Step.Type.LOAD && order != null) order.loaded = true;
        if (s.type() == Step.Type.LOAD && s.contact() != null && s.contact().startsWith(TemplateExpander.JOIN)) {
            event("parcelJoined", INFO, m, t, t.agentId, m.title + ": " + order.name + "의 물품도 " + t.agentId + "에 실음");
            tell(m, t, order.name + "의 물품도 싣고 출발");
            return;
        }
        d.loaded = s.type() == Step.Type.LOAD;
        if (d.loaded && d.from != null) d.from.full = false; // 칸은 닫힌 뒤에 비운다
        if (s.type() == Step.Type.DROP) {
            long over = Duration.between(d.deadline, now).toSeconds();
            boolean slow = over > 0 && !d.returning;
            event("parcelStored", slow ? WARN : INFO, m, t, t.agentId, m.title + ": " + t.agentId + "가 " + (d.returning ? d.back : d.to).place() + "에 화물을 넣음" + (slow ? " (기한보다 " + (over + 59) / 60 + "분 늦음)" : ""));
            desk.stored(m, now, config);
            return;
        }
        if (d.loaded) {
            event("parcelLoaded", INFO, m, t, t.agentId, m.title + ": " + t.agentId + "에 화물을 실음");
            tell(m, t, t.agentId + "가 화물을 싣고 출발");
            return;
        }
        d.result = s.type() == Step.Type.HANDOVER ? Result.DELIVERED : Result.RETURNED;
        d.finishedAt = now;
        long late = Duration.between(d.deadline, now).toSeconds();
        if (d.result == Result.DELIVERED) tell(m, t, "전달 완료");
        if (d.result == Result.DELIVERED) event("parcelDelivered", late > 0 ? WARN : INFO, m, t, t.agentId, m.title + ": 수령인에게 전달함" + (late > 0 ? " (기한보다 " + (late + 59) / 60 + "분 늦음)" : ""));
        else event("parcelReturned", WARN, m, t, t.agentId, m.title + ": 화물을 " + (d.returnToBase ? "로봇 거점" : d.pickupName) + "에 돌려놓음");
        if (d.result == Result.RETURNED) tell(m, t, "화물을 " + (d.returnToBase ? "로봇 거점에 보관함" : "돌려드림"));
    }

    /** 연계 배송에서 화물이 지금 어디 있는지 적는다. 배송로봇 배송과 똑같이 처리할 단계이면 false */
    private boolean relayed(Mission m, Task t, Step s) {
        Mission.Relay r = m.relay;
        switch (s.type()) {
            case LOAD, RECEIVE -> {
                r.holder = t.agentId;
                r.heldAt = null;
                m.delivery.loaded = true;
                event("parcelLoaded", INFO, m, t, t.agentId, m.title + ": " + (s.type() == Step.Type.LOAD ? t.agentId + "에 화물을 실음" : t.agentId + "가 " + s.with() + "에게서 화물을 받음"));
                if (s.type() == Step.Type.LOAD) tell(m, t, t.agentId + "가 화물을 싣고 출발");
            }
            case DROP -> {
                r.holder = null;
                r.heldAt = t.staffHours.isEmpty() ? r.locker : hubNear(m, t.agentId);
                m.delivery.loaded = false;
                event("parcelAtHub", INFO, m, t, t.agentId, m.title + ": 화물을 " + r.heldAt + (t.staffHours.isEmpty() ? "에 넣음" : "의 현장요원에게 넘김"));
            }
            case BOARD -> {
                r.ridingIn = s.with();
                event("robotBoarded", INFO, m, t, t.agentId, m.title + ": " + t.agentId + "가 " + s.with() + "에 탐");
            }
            case ALIGHT -> {
                event("robotAlighted", INFO, m, t, t.agentId, m.title + ": " + t.agentId + "가 " + r.ridingIn + "에서 내림");
                r.ridingIn = null;
            }
            case HANDOVER, UNLOAD -> {
                r.holder = null;
                return false;
            }
            default -> {}
        }
        return true;
    }

    private String hubNear(Mission m, String agentId) {
        VehicleState v = fleet.state(agentId);
        return m.relay.hubs.stream().min(Comparator.comparingDouble(h -> Math.hypot(h.x() - v.x(), h.y() - v.y()))).orElseThrow().name();
    }

    /** 차량이 아니라 중계거점이나 보관함에 있는 화물의 위치. 그렇지 않으면 null */
    private static String parcelAt(Mission m) {
        return m.relay == null || m.relay.holder != null || m.delivery.result == Result.DELIVERED || m.delivery.result == Result.RETURNED ? null : m.relay.heldAt;
    }

    /** 승객이 타고 내릴 시간이 지나면 타거나 내린 것으로 본다. */
    private void passengersDone(Mission m, Task t) {
        Call c = m.call;
        if (!c.onboard) {
            c.onboard = true;
            if (c.boardedAt == null) c.boardedAt = now;
            event("passengersBoarded", INFO, m, t, t.agentId, m.title + ": 승객 " + c.passengers + "명이 " + t.agentId + "에 " + (c.stranded ? "옮겨 탐" : "탑승"));
            Task ride = m.goes(TemplateExpander.ALIGHTING);
            VehicleState v = fleet.state(t.agentId);
            Instant at = ride == null || ride == t ? callEta(m) : travel.finish(now, v.x(), v.y(), ride.steps, ride.progress, ride.steps.size(), fleet.agent(t.agentId));
            share(m, t.agentId + (c.stranded ? "로 갈아탐" : "에 탐") + (at == null ? "" : ". 도착 예상 " + hm(at)));
            c.stranded = false;
            if (c.strandedIn != null) {
                VehicleState old = fleet.state(c.strandedIn);
                String id = c.strandedIn;
                c.strandedIn = null;
                if (old != null && !old.faulted()) sendHome(id);
            }
        } else {
            c.onboard = false;
            c.result = c.endEarly ? Result.ALIGHTED : Result.DELIVERED;
            c.finishedAt = now;
            event("passengersAlighted", INFO, m, t, t.agentId, m.title + ": 승객 하차");
            share(m, "하차 완료");
            tell(m, t, "하차 완료. 이용해 주셔서 고맙습니다");
        }
    }

    private void fail(Mission m) {
        if (m.state != State.CANCELLED && !m.cancelling) share(m, "차량을 보내지 못해 끝남");
        if (m.state != State.CANCELLED && !m.cancelling) tell(m, null, m.call != null ? "차량을 보내지 못함" : "배송하지 못함. 화물은 운영자가 확인하고 있음");
        m.request().result = Result.FAILED;
        m.request().finishedAt = now;
        dirty.add(m);
    }

    private void stepDone(Mission m, Task t, Step s) {
        if (s.type() == Step.Type.MOVE && m.request() != null) reached(m, t, s);
        Contact c = s.contact() == null ? null : m.contacts.get(s.contact());
        if (c != null && c.device) {
            if (c.phase.compareTo(Phase.CONFIRMED) < 0) { // 로봇이 마치고 떠났는데 감지한 보고를 받지 못함
                c.declaredBy = "로봇의 인계 결과";
                confirm(m, t, s, c);
            }
            desk.left(m, s.contact());
        }
        if (c != null && c.phase == Phase.CONFIRMED) { // 옮긴 것은 확정할 때 이미 적었다
            leaveContact(m, t, c);
            return;
        }
        if (s.type().handlesCargo()) cargoDone(m, t, s);
        if (m.call != null && (s.type() == Step.Type.WAIT_PASSENGERS || s.type() == Step.Type.DWELL || s.type() == Step.Type.LET_OFF)) passengersDone(m, t);
        if (s.mark() == null) return;
        Trip trip = m.trip(s.trip());
        if (s.mark() == Step.Mark.DEPART) {
            trip.state = TripState.RUNNING;
            trip.actualDeparture = now;
            trip.agentId = t.agentId;
            long late = Duration.between(trip.departure, now).toSeconds();
            event("tripDeparted", late > m.toleranceSec ? WARN : INFO, m, t, t.agentId,
                    trip.label() + " 출발 (" + t.agentId + (late >= 60 ? ", " + late / 60 + "분 늦음)" : ")"));
        } else {
            trip.state = TripState.COMPLETED;
            event("tripCompleted", INFO, m, t, t.agentId, trip.label() + " 완료 (" + t.agentId + ")");
        }
    }

    /** 고객이 나와야 하는 곳에 닿았음을 알린다. */
    private void reached(Mission m, Task t, Step s) {
        Request r = m.request();
        if (m.call != null) {
            if (m.call.onboard && t.progress < t.steps.size() && t.steps.get(t.progress).contact() != null && t.steps.get(t.progress).contact().startsWith(TemplateExpander.VIA)) {
                tell(m, t, "경유지에 도착. 이 화면에서 문을 열고, 다 타고 내렸으면 알려 주세요");
                return;
            }
            if (m.call.onboard || m.call.boardedAt != null || t != m.tasks.getFirst()) return;
            m.call.arrivedAt = now;
            tell(m, t, t.agentId + "가 탑승지에 도착. " + hm(waitsUntil(m)) + "까지 기다립니다");
        } else if (m.delivery.from == null && cancelStage(m).equals("차량이 가는 중") && s.x() == r.pickupX && s.y() == r.pickupY) {
            tell(m, t, m.delivery.order != null ? t.agentId + "가 " + m.delivery.order.name + "에 도착해 물품을 싣는 중" : t.agentId + "가 싣는 곳에 도착. 비밀번호로 인증하고 실어 주세요");
        } else if (!m.delivery.returning && m.delivery.to == null && s.x() == r.destX && s.y() == r.destY) {
            tell(m, t, t.agentId + "가 받는 곳에 도착. " + ("qr".equals(m.delivery.handoverMethod) ? "QR코드" : "비밀번호") + "로 인증하고 받아 주세요");
        }
    }

    /** 곧 도착하면 한 번 알린다. */
    private void soon(Mission m) {
        Request r = m.request();
        if (r == null || r.soonNotified || r.result != null) return;
        Task t = m.tasks.stream().filter(x -> x.state == TaskState.RUNNING && x.progress < x.steps.size()).reduce((a, b) -> b).orElse(null);
        if (t == null || t.steps.get(t.progress).type() != Step.Type.MOVE) return;
        Step s = t.steps.get(t.progress);
        boolean last = m.call != null ? t == m.tasks.getFirst() && m.call.boardedAt == null : !m.delivery.returning && s.x() == r.destX && s.y() == r.destY;
        VehicleState v = fleet.state(t.agentId);
        if (!last || v == null || v.faulted()) return;
        Instant at = travel.finish(now, v.x(), v.y(), t.steps, t.progress, t.progress + 1, fleet.agent(t.agentId));
        if (at.isAfter(now.plus(ARRIVING))) return;
        r.soonNotified = true;
        dirty.add(m);
        tell(m, t, t.agentId + "가 곧 도착, 도착 예상 " + hm(at));
    }

    private void faults(Mission m) {
        Set<Integer> seen = new HashSet<>();
        for (Task t : m.tasks) {
            if (t.state.isFinal() || t.agentId == null || !seen.add(t.slot) || t.agentId.equals(m.disposeFor)) continue;
            VehicleState s = fleet.state(t.agentId);
            if (s == null || !s.faulted() || m.rules.stream().anyMatch(r -> t.id.equals(r.taskId) && "agentFailure".equals(r.event))) continue;
            event("agentFailure", WARN, m, t, t.agentId, t.agentId + " 고장 (" + t.title + " 중)");
            if (m.call != null && m.call.onboard) strand(m, t, s);
            exception(m, "agentFailure", t);
        }
    }

    /** 승객을 태운 차량이 고장 남. 목적지에 이미 도착했으면 운행은 마친 것으로 보고, 아니면 대체 차량이 이 자리로 와서 옮겨 태우게 한다. */
    private void strand(Mission m, Task t, VehicleState at) {
        Call c = m.call;
        c.onboard = false;
        dirty.add(m);
        if (t == m.tasks.getLast()) {
            c.result = Result.DELIVERED;
            c.finishedAt = now;
            event("arrivedWithFault", ALERT, m, t, t.agentId, m.title + ": 하차지에 도착한 뒤 고장. 승객이 내렸는지 확인 필요");
            return;
        }
        c.stranded = true;
        c.strandedIn = t.agentId;
        c.choice = null;
        c.chooseBy = now.plus(CHOOSING);
        tell(m, t, t.agentId + "가 고장 남. 이 화면에서 기다리기, 다른 차량으로 갈아타기, 여기서 내리기 가운데 골라 주세요. " + hm(c.chooseBy) + "까지 고르지 않으면 다른 차량을 보냅니다");
        Task first = m.tasks.getFirst();
        first.title = "고장 난 곳으로 승객을 태우러 이동";
        first.steps = new ArrayList<>(List.of(Step.move(at.x(), at.y(), "고장 난 곳", null, first.steps.getFirst().maxSpeedKph(), null)));
        // 그 자리에서 수리되면 남은 길을 이어 간다 (repaired)
    }

    private void assign(Mission m) {
        if (m.relay != null) {
            assignRelay(m);
            return;
        }
        for (Task t : m.tasks) {
            if (t.state != TaskState.WAITING || !t.after.stream().allMatch(a -> m.task(a).state == TaskState.COMPLETED)) continue;
            if (t.agentId != null) { // 앞 태스크와 같은 차량
                if (!fleet.state(t.agentId).faulted() && loads.turn(m, t)) start(m, t);
                continue;
            }
            if (m.delivery != null) {
                assignDelivery(m, t);
                continue;
            }
            if (m.call != null) {
                assignCall(m, t);
                continue;
            }
            Trip first = m.trips.stream().filter(x -> x.slot == t.slot && x.state == TripState.PLANNED).findFirst().orElse(null);
            if (first == null) {
                killSlot(m, t.slot);
                continue;
            }
            Step target = t.steps.stream().filter(s -> s.type() == Step.Type.MOVE && !s.home()).findFirst().orElse(null);
            double x = target == null ? 0 : target.x(), y = target == null ? 0 : target.y();
            var c = fleet.candidates(m.allowedAgents, FleetRegistry.need(m, t), this::busy);
            Optional<Agent> pick = choose(m, t, x, y, c);
            if (pick.isPresent()) {
                VehicleState s = fleet.state(pick.get().id());
                Instant arrive = travel.finish(now, s.x(), s.y(), withHome(t.steps, pick.get()), 0, t.steps.size(), pick.get());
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

    // ---------- 할당 ----------

    /** 일 하나에 차량 하나를 고른다. */
    private Optional<Agent> choose(Mission m, Task t, double x, double y, FleetRegistry.Candidates c) {
        if (c.agents().isEmpty()) return Optional.empty();
        String id = solve(List.of(new Allocator.Job(m.id, t.id, x, y, null, Turns.level(m, now), null, options(c.agents(), x, y)))).get(m.id);
        return Optional.ofNullable(id).map(fleet::agent);
    }

    private List<Allocator.Option> options(List<Agent> agents, double x, double y) {
        return agents.stream().map(a -> {
            VehicleState v = fleet.state(a.id());
            return new Allocator.Option(a, v, travel.seconds(a, v.x(), v.y(), x, y));
        }).toList();
    }

    /** 알고리즘을 부르고 답을 확인한다. 답이 규칙에 어긋나거나 알고리즘이 멈추면 기본 알고리즘으로 대신한다. */
    private Map<String, String> solve(List<Allocator.Job> jobs) {
        try {
            Map<String, String> out = allocator.assign(now, jobs);
            String wrong = wrong(jobs, out);
            if (wrong == null) return out;
            allocatorFailed(wrong);
        } catch (RuntimeException e) {
            allocatorFailed(e.toString());
        }
        return SPARE.assign(now, jobs);
    }

    private void allocatorFailed(String why) {
        if (why.equals(allocatorFault)) return; // 같은 문제를 매초 알리지 않는다
        allocatorFault = why;
        events.add("allocatorFailed", ALERT, null, null, null, "할당 알고리즘(" + allocator.getClass().getSimpleName() + ")의 답을 쓸 수 없어 기본 알고리즘으로 대신함: " + why);
    }

    private static String wrong(List<Allocator.Job> jobs, Map<String, String> out) {
        if (out == null) return "답이 없음";
        Set<String> used = new HashSet<>();
        int known = 0;
        for (Allocator.Job j : jobs) {
            String id = out.get(j.missionId());
            if (id == null) {
                if (j.current() != null) return "이미 가고 있는 " + j.missionId() + "의 차량을 빼앗음";
                continue;
            }
            known++;
            if (j.options().stream().noneMatch(o -> o.agent().id().equals(id))) return j.missionId() + "에 후보가 아닌 " + id + "를 정함";
            if (!used.add(id)) return id + "를 두 번 정함";
        }
        return known == out.size() ? null : "묻지 않은 임무가 들어 있음";
    }

    /** 배송이나 호출의 시작 지점으로 가는 중이라 아직 차량을 바꿀 수 있는지 */
    private boolean switchable(Mission m) {
        if (m.request() == null || m.relay != null || m.held || m.state.isFinal() || !m.rules.isEmpty()) return false;
        if (m.call != null && (m.call.reservedAt != null || m.call.stranded)) return false; // 예약은 시각에 맞춰 떠난 것이다
        Task t = m.tasks.getFirst();
        if (t.agentId == null || t.progress > 0 || t.state != TaskState.RUNNING && t.state != TaskState.ASSIGNED || t.steps.getFirst().type() != Step.Type.MOVE) return false;
        VehicleState v = fleet.state(t.agentId);
        return v != null && !v.faulted() && !loads.shared(t.agentId);
    }

    /** 배송이 기한에 맞으려면 늦어도 언제 픽업지에 닿아야 하는지 */
    private Instant due(Mission m, Agent a) {
        if (m.call != null) return m.call.deadline;
        List<Step> rest = new ArrayList<>();
        for (Task t : m.tasks) rest.addAll(t.steps);
        int to = 0;
        while (to < rest.size() && !delivers(rest.get(to))) to++;
        Step first = rest.getFirst();
        Instant end = travel.finish(now, first.x(), first.y(), rest, 1, Math.min(to + 1, rest.size()), a);
        return m.delivery.deadline.minus(Duration.between(now, end));
    }

    /**
     * 기다리는 배송과, 시작 지점으로 가는 중인 배송과 호출을 한꺼번에 놓고 차량을 정한다.
     *
     * @param from 이 배송부터 차례대로. 연계 배송이 기다리고 있으면 그 앞까지만 정해 차례를 지킨다. null이면 가는 중인 것만 다시 따진다
     */
    private void dispatch(Mission from) {
        long start = System.nanoTime();
        List<Mission> moving = allocator.revises() ? missions.values().stream().filter(this::switchable).toList() : List.of();
        List<Mission> waiting = new ArrayList<>();
        Set<String> promised = new HashSet<>(); // 다음 호출이 기다리는 차량은 하던 일을 바꾸지 않는다
        boolean on = false;
        for (Mission m : turns) {
            if (m.state.isFinal()) continue;
            if (m.call != null && m.call.plannedAgent != null && m.tasks.getFirst().agentId == null) promised.add(m.call.plannedAgent);
            if (m == from) on = true;
            Task t = m.tasks.getFirst();
            if (!on || m.held || t.agentId != null || t.state != TaskState.WAITING) continue;
            if (m.relay != null) on = false;
            else if (m.delivery != null && called(m)) waiting.add(m);
        }
        waiting.forEach(m -> dispatched.add(m.id));
        moving = moving.stream().filter(m -> !promised.contains(m.tasks.getFirst().agentId)).toList();
        Set<String> movable = new HashSet<>();
        moving.forEach(m -> movable.add(m.tasks.getFirst().agentId));
        Set<String> busy = busyAgents();
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        Map<String, List<String>> assigned = new LinkedHashMap<>();
        List<Mission> all = new ArrayList<>(moving);
        all.addAll(waiting);
        all.forEach(m -> assigned.computeIfAbsent(m.serviceId, s -> config.assignedAgents(s, local.toLocalDate(), local.toLocalTime())));
        // 처음 가는 곳은 길을 새로 찾아야 해서 여럿이면 나누어 구한다. 읽기만 하고 아무것도 바꾸지 않는다
        List<Allocator.Job> jobs = all.parallelStream().map(m -> job(m, assigned.get(m.serviceId), id -> busy.contains(id) && !movable.contains(id) || promised.contains(id))).filter(Objects::nonNull).toList();
        if (jobs.stream().allMatch(j -> j.options().size() == 1 && j.current() != null)) return;
        Map<String, String> picks = solve(jobs);
        allocationMs = (System.nanoTime() - start) / 1_000_000;
        if (allocationMs > SLOW_MS) events.add("allocationSlow", WARN, null, null, null, "차량 할당에 " + allocationMs + "ms가 걸림 (일 " + jobs.size() + "건, 목표 " + SLOW_MS + "ms)");
        List<Mission> change = new ArrayList<>();
        for (Mission m : moving) if (!picks.get(m.id).equals(m.tasks.getFirst().agentId)) change.add(m);
        Map<String, String> before = new LinkedHashMap<>();
        for (Mission m : change) before.put(m.id, m.tasks.getFirst().agentId);
        for (Mission m : change) m.request().soonNotified = false;
        for (Mission m : change) for (Task t : m.tasks) rewind(t); // 차량을 서로 바꿀 수 있으므로 모두 멈춘 뒤에 새로 준다
        for (Mission m : waiting) if (picks.containsKey(m.id)) change.add(m);
        for (Mission m : change) {
            Task t = m.tasks.getFirst();
            Agent a = fleet.agent(picks.get(m.id));
            m.allowedAgents = new ArrayList<>(assigned.get(m.serviceId));
            give(m, t, a);
            String old = before.get(m.id);
            start(m, t);
            if (old == null) continue;
            event("switched", INFO, m, t, a.id(), m.title + "을 " + old + " 대신 더 빨리 닿는 " + a.id() + "가 맡음");
            if (m.call != null) tell(m, t, "차량이 " + a.id() + "로 바뀜, 도착 예상 " + hm(callEta(m)));
        }
        before.values().forEach(this::sendHome); // 다른 일을 받았으면 그 일을 한다
    }

    /** m의 시작 지점으로 갈 수 있는 차량과 걸리는 시간. 갈 차량이 없으면 null */
    private Allocator.Job job(Mission m, List<String> ids, Predicate<String> taken) {
        Task t = m.tasks.getFirst();
        Step go = t.steps.getFirst();
        List<Agent> fit = new ArrayList<>(fleet.candidates(ids, FleetRegistry.need(m, t), taken).agents());
        if (t.agentId != null && fit.stream().noneMatch(a -> a.id().equals(t.agentId))) fit.add(fleet.agent(t.agentId)); // 떠날 때는 조건에 맞았다
        if (fit.isEmpty()) return null;
        List<Allocator.Option> options = options(fit, go.x(), go.y());
        if (m.call != null) { // 승객과 약속한 시각이나 지금 가는 차량보다 늦어지면 바꾸지 않는다
            double current = options.stream().filter(o -> o.agent().id().equals(t.agentId)).findFirst().orElseThrow().seconds();
            double limit = Math.max(current, Duration.between(now, m.call.deadline).toSeconds());
            options = options.stream().filter(o -> o.seconds() <= limit).toList();
        }
        return new Allocator.Job(m.id, t.id, go.x(), go.y(), due(m, options.getFirst().agent()), Turns.level(m, now), t.agentId, options);
    }

    private Set<String> busyAgents() {
        Set<String> out = new HashSet<>();
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            if (m.call != null && m.call.strandedIn != null) out.add(m.call.strandedIn);
            for (Task t : m.tasks) if (t.agentId != null && !t.state.isFinal()) out.add(t.agentId);
        }
        return out;
    }

    /** 떠난 차량의 일을 다시 따져 볼 만한 변화가 있었는지. 빈 차량이나 가는 중인 일이 달라졌을 때만 본다 */
    private void revise() {
        if (!allocator.revises()) return;
        List<String> moving = missions.values().stream().filter(this::switchable).map(m -> m.id + "=" + m.tasks.getFirst().agentId).toList();
        Set<String> busy = busyAgents();
        List<String> free = moving.isEmpty() ? List.of() : fleet.agents().stream().map(Agent::id).filter(id -> !busy.contains(id) && fleet.state(id) != null && !fleet.state(id).faulted()).toList();
        List<List<String>> scene = List.of(moving, free);
        if (scene.equals(revised)) return;
        revised = scene;
        if (!moving.isEmpty()) dispatch(null);
    }

    /** 배송 요청에는 바로 로봇을 정한다. 모두 바쁘면 우선순위가 높은 요청부터, 같으면 먼저 들어온 요청부터 차례를 기다리고, 기한이 지나면 포기한다. */
    private void assignDelivery(Mission m, Task t) {
        if (!called(m)) return;
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        if (!dispatched.contains(m.id)) dispatch(m);
        if (t.agentId != null) return;
        List<String> ids = config.assignedAgents(m.serviceId, local.toLocalDate(), local.toLocalTime());
        Agent with = !m.delivery.pbv ? null : loads.join(m, fleet.candidates(ids, FleetRegistry.need(m, t), id -> !loads.fits(m, id)).agents());
        if (with != null) { // 빈 차량이 없으면 다른 배송을 나르는 PBV의 남는 구획에 싣는다
            m.allowedAgents = new ArrayList<>(ids);
            give(m, t, with);
            begin(m, t);
            return;
        }
        if (m.delivery.keepTrying) {
            lateDispatch(m);
        } else if (m.delivery.order == null && now.isAfter(m.delivery.deadline)) {
            event("deliveryFailed", ALERT, m, t, null, m.title + ": 기한까지 로봇을 찾지 못해 배송하지 못함. 고객 안내 필요");
            killSlot(m, t.slot);
            return;
        }
        if (m.delivery.order == null && !m.delivery.keepTrying) waits(m);
        if (!t.waitingReported && ids.stream().noneMatch(this::busy)) {
            t.waitingReported = true;
            dirty.add(m);
            event("noCandidate", ALERT, m, t, null, m.title + "에 보낼 로봇이 없음: " + (ids.isEmpty() ? "지금 배정된 로봇이 없음" : fleet.candidates(ids, FleetRegistry.need(m, t), this::busy).rejected()));
        }
    }

    /** 화물을 이미 맡았거나 변경을 받아들였으므로, 기한이 지나도 로봇을 계속 찾는다. */
    void keepTrying(Mission m) {
        m.delivery.keepTrying = true;
        m.delivery.callAt = now;
        m.delivery.waitNotified = false;
        dirty.add(m);
    }

    private void lateDispatch(Mission m) {
        if (m.delivery.waitNotified || now.isBefore(m.delivery.callAt.plus(LATE_DISPATCH))) return;
        m.delivery.waitNotified = true;
        dirty.add(m);
        event("dispatchLate", WARN, m, null, null, m.title + ": " + LATE_DISPATCH.toMinutes() + "분이 지나도록 로봇을 찾지 못해 계속 찾는 중");
        tell(m, null, "배차가 늦어지고 있습니다. 로봇이 나는 대로 보냅니다");
    }

    /** 배송을 마치는 단계 */
    private static boolean delivers(Step s) {
        return s.type() == Step.Type.HANDOVER || Lockers.FROM_ROBOT.equals(s.contact());
    }

    /** 받는 곳의 접점 */
    private static String end(Mission m) {
        return m.delivery.to != null ? Lockers.FROM_ROBOT : TemplateExpander.DESTINATION;
    }

    /** 호출에는 가장 가까운 빈 차량을 정한다. 예약은 제시간에 도착할 만큼만 일찍 떠난다. */
    private void assignCall(Mission m, Task t) {
        Call c = m.call;
        // 예약은 탑승할 시각에 배정된 차량이 미리 떠날 수 있어야 한다
        ZonedDateTime local = (c.reservedAt != null && c.reservedAt.isAfter(now) ? c.reservedAt : now).atZone(RouteMissionPlanner.KST);
        List<String> ids = config.assignedAgents(m.serviceId, local.toLocalDate(), local.toLocalTime());
        var list = fleet.candidates(ids, FleetRegistry.need(m, t), this::busy);
        Optional<Agent> pick = choose(m, t, c.pickupX, c.pickupY, list);
        if (pick.isPresent() && c.reservedAt == null && !now.isAfter(c.latestPickup)) {
            // 약속한 시각은 plan이 정한 차례로 어림한 것이므로 차량도 그대로 정한다. 먼저 빈 차량을 아무 호출에나 주면 뒤 호출의 약속이 깨진다
            Free planned = plan(m, ids);
            if (planned != null && busy(planned.agent.id())) return;
            if (planned != null) pick = Optional.of(planned.agent);
        }
        if (pick.isPresent()) {
            VehicleState v = fleet.state(pick.get().id());
            Instant arrive = travel.finish(now, v.x(), v.y(), t.steps, 0, t.steps.size(), pick.get());
            if (c.reservedAt != null && arrive.plus(MARGIN).isBefore(c.reservedAt)) return; // 아직 떠날 때가 아니다
            m.allowedAgents = new ArrayList<>(ids);
            give(m, t, pick.get());
            if (c.onHold) {
                c.onHold = false;
                CallPlanner.promise(m, arrive);
                share(m, "차량을 찾음. 탑승 예정 " + hm(c.deadline));
            }
            start(m, t);
        } else if (now.isAfter(c.latestPickup)) {
            event("callFailed", ALERT, m, t, null, m.title + ": 최대 대기 시간 안에 보낼 차량이 없어 태우지 못함. 승객 안내 필요");
            killSlot(m, t.slot);
        } else if (!t.waitingReported && ids.stream().noneMatch(this::busy) && (c.reservedAt == null || !now.isBefore(c.reservedAt.minus(MARGIN)))) {
            t.waitingReported = true;
            dirty.add(m);
            event("noCandidate", ALERT, m, t, null, m.title + "에 보낼 차량이 없음: " + (ids.isEmpty() ? "지금 배정된 차량이 없음" : list.rejected()));
        }
    }

    // ---------- 연계 배송: 차량 여러 대가 함께 하는 임무 ----------

    /** 필요한 차량을 한꺼번에 정하고, 앞 일이 끝난 태스크를 시작시킨다. 일부만 정하면 서로 상대의 차량을 기다리며 멈출 수 있다. */
    private void assignRelay(Mission m) {
        detour(m);
        if (m.tasks.stream().anyMatch(t -> !t.ride && !t.state.isFinal() && t.agentId == null)) {
            formTeam(m);
            return;
        }
        Map<String, Instant> ends = null;
        for (Task t : m.tasks) {
            if (t.ride || t.state != TaskState.WAITING || !ready(m, t)) continue;
            if (t.arriveWith != null && m.task(t.arriveWith).state != TaskState.COMPLETED) {
                if (ends == null) ends = forecast(m);
                Agent a = fleet.agent(t.agentId);
                VehicleState v = fleet.state(t.agentId);
                Instant arrive = travel.finish(now, v.x(), v.y(), t.steps, 0, t.steps.size(), a);
                Instant meet = ends.get(t.arriveWith);
                if (meet == null || arrive.plus(MEET_MARGIN).isBefore(meet)) continue; // 아직 떠날 때가 아니다
            }
            if (!ConfigSnapshot.within(t.staffHours, now)) {
                if (!t.waitingReported) {
                    t.waitingReported = true;
                    dirty.add(m);
                    event("staffOffDuty", INFO, m, t, t.agentId, m.title + ": 현장요원 근무 시간을 기다림 (" + hm(Forecast.onDuty(t.staffHours, now)) + "부터)");
                }
                continue;
            }
            if (t.bay != null && !t.bay.equals(bay(m, t.slot)) && !bayOpen(m, t)) {
                if (!t.waitingReported) {
                    t.waitingReported = true;
                    dirty.add(m);
                    event("hubFull", INFO, m, t, t.agentId, m.title + ": " + hubName(m, t.bay) + "의 환적 자리가 빌 때까지 " + t.agentId + "가 떠나지 않고 기다림");
                }
                continue;
            }
            if (t.syncWith.stream().map(m::task).allMatch(o -> o.state != TaskState.WAITING || ready(m, o))) {
                start(m, t);
                continue;
            }
            if (m.relay.ride != null) continue; // 시각표대로 오는 운행편을 기다린다
            if (t.readySince == null) {
                t.readySince = now;
                dirty.add(m);
            } else if (!t.waitingReported && t.waitMin != null && now.isAfter(t.readySince.plusSeconds(t.waitMin * 60L))) {
                t.waitingReported = true;
                dirty.add(m);
                event("deadlineRisk", WARN, m, t, t.agentId, m.title + ": " + t.agentId + "가 중계거점에서 상대를 " + t.waitMin + "분 넘게 기다림");
                exception(m, "deadlineRisk", t);
            }
        }
    }

    /** 이 자리의 PBV가 지금 차지하고 있는 중계거점. 그곳으로 가는 길이거나 그곳에 서 있다. 없으면 null */
    private static String bay(Mission m, int slot) {
        String hub = null;
        List<Task> tasks = m.slot(slot);
        if (tasks.stream().allMatch(t -> t.state.isFinal())) return null; // 할 일을 마치면 곧바로 거점을 떠난다
        for (Task t : tasks) {
            if (t.state == TaskState.FAILED) return null;
            if (t.state != TaskState.WAITING) hub = t.bay;
        }
        return hub;
    }

    private int capacity(String hub) {
        Map<String, Object> h = config.relayHubs().get(hub);
        return h != null && h.get("capacity") instanceof Number n ? n.intValue() : 1; // 스키마의 기본값
    }

    private static String hubName(Mission m, String hub) {
        return m.relay.hubs.stream().filter(h -> h.id().equals(hub)).findFirst().orElseThrow().name();
    }

    /** t의 거점으로 지금 떠나도 되는지 */
    private boolean bayOpen(Mission m, Task t) {
        List<String> rest = m.slot(t.slot).stream().filter(w -> w.state == TaskState.WAITING && w.bay != null && !w.bay.equals(t.bay)).map(w -> w.bay).distinct().toList();
        return Bays.allows(holds(), new Bays.Hold(t.agentId, t.bay, rest, false), this::capacity);
    }

    private List<Bays.Hold> holds() {
        List<Bays.Hold> holds = new ArrayList<>();
        for (Mission o : missions.values()) {
            if (o.relay == null || o.state.isFinal()) continue;
            for (Task x : o.tasks) {
                if (x.sameAgentAs != null || x.agentId == null) continue;
                String hub = bay(o, x.slot);
                if (hub != null) holds.add(new Bays.Hold(x.agentId, hub, o.slot(x.slot).stream().filter(w -> w.state == TaskState.WAITING && w.bay != null && !w.bay.equals(hub)).map(w -> w.bay).distinct().toList(),
                        fleet.state(x.agentId).faulted()));
            }
        }
        broken(holds.stream().map(Bays.Hold::agentId).toList()).forEach((id, hub) -> holds.add(new Bays.Hold(id, hub, List.of(), true)));
        return holds;
    }

    /** 고장 난 PBV가 자리를 모두 차지해, 고칠 때까지 아무도 들어갈 수 없는 중계거점 */
    private Set<String> blocked() {
        Map<String, Integer> stuck = new LinkedHashMap<>();
        for (Bays.Hold h : holds()) if (h.stuck()) stuck.merge(h.hub(), 1, Integer::sum);
        stuck.entrySet().removeIf(e -> e.getValue() < capacity(e.getKey()));
        return stuck.keySet();
    }

    /** 앞으로 PBV가 들어가야 하는 중계거점. 이미 자리를 잡은 곳은 뺀다 */
    private static Set<String> ahead(Mission m) {
        Set<String> out = new LinkedHashSet<>();
        for (Task t : m.tasks) if (t.state == TaskState.WAITING && t.bay != null && !t.bay.equals(bay(m, t.slot))) out.add(t.bay);
        return out;
    }

    /** 들어가야 할 중계거점이 고장 난 PBV로 막혔으면, 화물이 아직 그 거점에 들어가지 않은 동안 다른 거점으로 바꾼다. */
    private void detour(Mission m) {
        if (!m.rules.isEmpty()) return; // 대신할 차량부터 정한다
        Set<String> blocked = blocked();
        List<String> stuck = ahead(m).stream().filter(blocked::contains).toList();
        if (stuck.isEmpty()) {
            m.relay.detourAt = null;
            return;
        }
        if (m.relay.detourAt != null && now.isBefore(m.relay.detourAt)) return;
        boolean first = m.relay.detourAt == null;
        m.relay.detourAt = now.plus(DETOUR_RETRY);
        dirty.add(m);
        String where = hubName(m, stuck.getFirst());
        Instant eta = relayEta(m);
        RelayPlanner.Detours d = eta == null ? null : relays.detours(config, m, now, lockers());
        Mission best = null;
        Instant soonest = eta == null ? null : eta.minus(DETOUR_GAIN);
        if (d != null) {
            for (Mission alt : d.others()) {
                Mission n = Detour.graft(m, d.base(), alt);
                if (n == null || ahead(n).stream().anyMatch(blocked::contains)) continue;
                Instant at = forecast(n).get(handover(n).id);
                if (at == null || !at.isBefore(soonest)) continue;
                best = n;
                soonest = at;
            }
        }
        if (best == null) {
            if (first) event("hubBlocked", WARN, m, null, null, m.title + ": " + where + "이 고장 난 PBV로 막혔고 바꿔 갈 거점이 없음. 고쳐서 비울 때까지 기다림");
            return;
        }
        for (Task t : m.tasks) if (!best.tasks.contains(t)) rewind(t);
        m.tasks = best.tasks;
        m.relay.hubs = best.relay.hubs;
        m.relay.locker = best.relay.locker;
        m.relay.cell = best.relay.cell;
        m.relay.detourAt = null;
        bayPlan = null;
        String to = String.join(", ", m.relay.hubs.stream().map(Mission.HubStop::name).toList());
        event("hubChanged", WARN, m, null, null, m.title + ": " + where + "이 고장 난 PBV로 막혀 중계거점을 바꿈 (" + to + "), 도착 예상 " + hm(soonest));
    }

    /** 이미 쓰고 있거나 쓰기로 한 보관함 칸 */
    public Lockers.Ledger lockers() {
        return desk.ledger(missions.values());
    }

    /** 맡은 일은 없어졌지만 고장 나서 중계거점에 그대로 서 있는 PBV와 그 거점 */
    private Map<String, String> broken(Collection<String> counted) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Agent a : fleet.agents()) {
            VehicleState v = fleet.state(a.id());
            if (v == null || !v.faulted() || counted.contains(a.id()) || !a.capabilities().contains("navigate.road")) continue;
            config.relayHubs().forEach((id, h) -> {
                if (Math.hypot(Docs.num(Docs.get(h, "location", "x")) - v.x(), Docs.num(Docs.get(h, "location", "y")) - v.y()) <= BAY_M) out.put(a.id(), id);
            });
        }
        return out;
    }

    /** m의 차량이 만날 수 있는, 다른 임무가 환적 자리를 차지할 시간. 나중에 들어온 임무는 지금 이미 차지한 것만 따진다 */
    private List<Bays.Visit> taken(Mission m) {
        if (bayPlan == null) {
            bayPlan = new LinkedHashMap<>();
            List<String> holders = new ArrayList<>();
            for (Mission o : missions.values()) {
                if (o.relay == null || o.state.isFinal()) continue;
                for (Task t : o.tasks) if (t.agentId != null && bay(o, t.slot) != null) holders.add(t.agentId);
            }
            bayPlan.put("", broken(holders).values().stream().map(hub -> new Bays.Visit(hub, now, now.plus(BLOCKED_BAY), true)).toList());
            // 차량을 아직 정하지 않은 임무는 언제 시작할지 알 수 없어 넣지 않는다
            for (Mission o : missions.values()) if (o.relay != null && !o.state.isFinal() && o.tasks.stream().anyMatch(t -> !t.state.isFinal() && t.agentId != null)) {
                List<Bays.Visit> visits = new ArrayList<>(forecast(o, crew(o)).visits());
                for (Task t : o.tasks) { // 고장 난 차량은 고칠 때까지 자리를 비우지 못한다
                    String hub = t.sameAgentAs != null || t.agentId == null || !fleet.state(t.agentId).faulted() ? null : bay(o, t.slot);
                    if (hub == null) continue;
                    visits.removeIf(v -> v.held() && v.hub().equals(hub));
                    visits.add(new Bays.Visit(hub, now, now.plus(BLOCKED_BAY), true));
                }
                bayPlan.put(o.id, visits);
            }
        }
        List<Bays.Visit> out = new ArrayList<>();
        boolean before = true;
        for (var e : bayPlan.entrySet()) {
            if (e.getKey().equals(m.id)) before = false;
            else for (Bays.Visit v : e.getValue()) if (before || v.held()) out.add(v);
        }
        return out;
    }

    private boolean ready(Mission m, Task t) {
        if (t.ride) return rides.here(m, t) != null;
        return !fleet.state(t.agentId).faulted() && t.after.stream().allMatch(a -> m.task(a).state == TaskState.COMPLETED);
    }

    private void formTeam(Mission m) {
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        List<String> ids = config.assignedAgents(m.serviceId, local.toLocalDate(), local.toLocalTime());
        Map<String, String> why = new LinkedHashMap<>();
        Map<Integer, Agent> team = team(m, ids, true, why);
        if (team != null && m.relay.ride != null) {
            String none = rides.book(m, forecast(m, team).ends(), now, config);
            if (none != null) {
                why.put("운행편", none);
                team = null;
            }
        }
        Task first = m.tasks.getFirst();
        if (team != null) {
            m.allowedAgents = new ArrayList<>(ids);
            for (Task t : m.tasks) if (t.sameAgentAs == null && !t.ride) give(m, t, team.get(t.slot));
            event("teamAssigned", INFO, m, first, null, m.title + "에 " + String.join(", ", team.values().stream().map(Agent::id).toList()) + " 할당" + (m.relay.ride == null ? "" : ", 간선은 " + m.relay.ride.name));
            Instant at = relayEta(m);
            tell(m, null, String.join(", ", team.values().stream().map(Agent::id).toList()) + "가 배차됨" + (at == null ? "" : ". " + hm(at) + "쯤 전달"));
        } else if (now.isAfter(m.delivery.deadline)) {
            event("deliveryFailed", ALERT, m, first, null, m.title + ": 기한까지 함께 나를 차량을 모으지 못해 배송하지 못함. 고객 안내 필요");
            killSlot(m, first.slot);
            return;
        } else {
            waits(m);
        }
        if (team == null && !first.waitingReported && ids.stream().noneMatch(this::busy)) {
            first.waitingReported = true;
            dirty.add(m);
            event("noCandidate", ALERT, m, first, null, m.title + "에 보낼 차량이 모자람: " + (ids.isEmpty() ? "지금 배정된 차량이 없음" : why));
        }
    }

    /**
     * 차량 자리마다 서로 다른 차량을, 첫 이동 시간의 합이 가장 짧게 고른다. 채울 수 없으면 null이고 why에 이유를 담는다.
     *
     * @param nowFree 지금 바로 보낼 수 있는 차량만 고른다. false면 바쁘거나 배터리가 모자란 차량도 넣는다
     */
    private Map<Integer, Agent> team(Mission m, List<String> ids, boolean nowFree, Map<String, String> why) {
        List<Task> roots = m.tasks.stream().filter(t -> t.sameAgentAs == null && !t.ride).toList();
        List<List<Agent>> choices = new ArrayList<>();
        for (Task t : roots) {
            FleetRegistry.Need need = FleetRegistry.need(m, t);
            List<Agent> fit;
            if (nowFree) {
                var c = fleet.candidates(ids, need, this::busy);
                fit = c.agents();
                if (fit.isEmpty()) why.put(t.title, c.rejected().toString());
            } else {
                Map<String, String> no = new LinkedHashMap<>();
                fit = new ArrayList<>();
                for (String id : ids) {
                    Agent a = fleet.agent(id);
                    String gap = a == null ? "등록되지 않음" : fleet.state(id) == null ? "연결 안 됨" : FleetRegistry.unfit(a, need);
                    if (gap == null) fit.add(a);
                    else no.put(id, gap);
                }
                if (fit.isEmpty()) why.put(t.title, no.toString());
            }
            choices.add(fit.stream().sorted(Comparator.comparingDouble(a -> distance(a, t))).limit(TEAM_CHOICES).toList());
        }
        Agent[] best = new Agent[roots.size()];
        double[] least = {Double.MAX_VALUE};
        pick(roots, choices, new ArrayList<>(), 0, best, least);
        if (least[0] == Double.MAX_VALUE) {
            if (why.isEmpty()) why.put("차량 수", "서로 다른 차량 " + roots.size() + "대가 필요함");
            return null;
        }
        Map<Integer, Agent> out = new LinkedHashMap<>();
        for (int i = 0; i < best.length; i++) out.put(roots.get(i).slot, best[i]);
        return out;
    }

    private void pick(List<Task> roots, List<List<Agent>> choices, List<Agent> picked, double sum, Agent[] best, double[] least) {
        if (sum >= least[0]) return;
        int i = picked.size();
        if (i == roots.size()) {
            least[0] = sum;
            picked.toArray(best);
            return;
        }
        for (Agent a : choices.get(i)) {
            if (picked.contains(a)) continue;
            picked.add(a);
            pick(roots, choices, picked, sum + distance(a, roots.get(i)), best, least);
            picked.removeLast();
        }
    }

    private double distance(Agent a, Task t) {
        VehicleState v = fleet.state(a.id());
        return travel.seconds(a, v.x(), v.y(), target(t).x(), target(t).y());
    }

    /** 태스크를 시작하러 처음 가는 곳 */
    private static Step target(Task t) {
        return t.steps.stream().filter(s -> s.type() == Step.Type.MOVE && !s.home()).findFirst().orElseThrow();
    }

    Map<String, Instant> forecast(Mission m) {
        Map<Integer, Agent> team = crew(m);
        if (team.isEmpty()) team = team(m, m.allowedAgents, false, new LinkedHashMap<>());
        return team == null ? Map.of() : forecast(m, team).ends();
    }

    private Map<Integer, Agent> crew(Mission m) {
        Map<Integer, Agent> team = new LinkedHashMap<>();
        for (Task t : m.tasks) if (!t.state.isFinal() && t.agentId != null) team.putIfAbsent(t.slot, fleet.agent(t.agentId));
        return team;
    }

    private Forecast.Result forecast(Mission m, Map<Integer, Agent> team) {
        Map<Integer, VehicleState> at = new LinkedHashMap<>();
        Map<Integer, String> holding = new LinkedHashMap<>();
        team.forEach((slot, a) -> {
            at.put(slot, fleet.state(a.id()));
            String hub = bay(m, slot);
            if (hub != null) holding.put(slot, hub);
        });
        return Forecast.of(m, team, at, holding, taken(m), this::capacity, rides.times(m), MEET_MARGIN, now, travel);
    }

    private static Task handover(Mission m) {
        return m.tasks.stream().filter(t -> t.steps.stream().anyMatch(s -> s.type() == Step.Type.HANDOVER)).findFirst().orElseThrow();
    }

    /** 아직 받지 않은 연계 배송을 지금 시작하면 전달을 마칠 시각. 할 수 있는 차량이 없으면 null이고 why에 이유를 담는다 */
    public Instant tryRelay(Mission m, Map<String, String> why) {
        Map<Integer, Agent> team = team(m, m.allowedAgents, true, new LinkedHashMap<>());
        if (team == null) team = team(m, m.allowedAgents, false, why);
        if (team != null && m.relay.ride != null) {
            String none = rides.book(m, forecast(m, team).ends(), now, config);
            if (none != null) why.put("운행편", none);
        }
        return team == null ? null : forecast(m, team).ends().get(handover(m).id);
    }

    private Instant relayEta(Mission m) {
        for (Task t : m.tasks) {
            if (t.state.isFinal() || t.agentId == null || !cargoLeft(m, t.slot)) continue;
            VehicleState v = fleet.state(t.agentId);
            if (v == null || v.faulted()) return null;
        }
        return forecast(m).get(handover(m).id);
    }

    /** 이 자리의 차량이 화물에 관해 할 일이 남았는지. 아니면 돌아가는 일만 남은 것이라 고장 나도 배송은 이어진다 */
    private static boolean cargoLeft(Mission m, int slot) {
        return m.slot(slot).stream().anyMatch(t -> t.state != TaskState.COMPLETED && t.steps.subList(t.progress, t.steps.size()).stream().anyMatch(s -> s.type().handlesCargo()));
    }

    /** 화물을 싣고 있거나 화물을 실은 로봇을 태운 차량은 다른 차량이 대신할 수 없다 */
    private static boolean engaged(Mission m, String agentId) {
        return agentId.equals(m.relay.holder) || agentId.equals(m.relay.ridingIn);
    }

    /** 고장 난 차량의 자리를 다른 차량이 처음부터 다시 한다. 만나고 있던 상대는 다시 기다린다. */
    private void retryRelay(Mission m, RuleRun r, Task t, List<String> ids) {
        Task first = m.slot(t.slot).getFirst();
        var c = fleet.candidates(ids, FleetRegistry.need(m, first), this::busy);
        Optional<Agent> pick = m.held ? Optional.empty() : choose(m, first, target(first).x(), target(first).y(), c);
        if (pick.isPresent()) {
            link.command(r.agentId, VehicleLink.Command.CANCEL_ORDER);
            for (Task o : m.slot(t.slot)) {
                for (String w : o.syncWith) if (!m.task(w).state.isFinal()) rewind(m.task(w));
                rewind(o);
            }
            give(m, first, pick.get());
            event("reassigned", INFO, m, first, pick.get().id(), pick.get().id() + "가 " + r.agentId + "를 대신해 " + m.title + "의 '" + first.title + "'부터 맡음");
            r.previousFailed = false;
        } else if (!now.isBefore(r.reassignUntil)) {
            giveUpReassign(m, r, t, c);
        } else {
            return;
        }
        r.reassignUntil = null;
        r.next++;
        runRules(m, r);
    }

    void rewind(Task t) {
        if (t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED) link.command(t.agentId, VehicleLink.Command.CANCEL_ORDER);
        t.state = TaskState.WAITING;
        t.progress = 0;
        t.startedAt = t.endedAt = t.readySince = null;
        t.waitingReported = t.parked = false;
    }

    /** 화물을 나를 수 없게 된 연계 배송을 끝낸다. 멀쩡한 차량은 거점으로 돌아간다. */
    private void abandon(Mission m) {
        Set<String> agents = agentsOf(m);
        for (Task t : m.tasks) if (!t.state.isFinal()) finish(t, TaskState.FAILED);
        String at = parcelAt(m);
        fail(m);
        if (at != null) event("parcelLeft", ALERT, m, null, null, m.title + " 화물이 " + at + "에 남아 있어 운영자가 다시 보내야 함");
        for (String a : agents) {
            link.command(a, VehicleLink.Command.CANCEL_ORDER);
            VehicleState v = fleet.state(a);
            if (v != null && !v.faulted()) sendHome(a);
        }
    }

    // ---------- 도착 예상 ----------

    /** 차량이 하던 일을 마치는 시각과 그때의 위치 */
    private static final class Free {
        Agent agent;
        Instant at;
        double x, y;
    }

    /** 새 호출 m에 가장 빨리 갈 수 있는 시각. 하던 일을 마치고 가는 차량과, 먼저 들어와 기다리는 호출까지 따진다. 그 차량을 m에 적어 둔다. 갈 차량이 없으면 null */
    public Instant earliestPickup(Mission m) {
        Free f = plan(m, m.allowedAgents);
        m.call.plannedAgent = f == null ? null : f.agent.id();
        return f == null ? null : arrive(f, m);
    }

    /** m을 맡을 차량과 그 차량이 비는 때. m보다 먼저 들어온 호출부터 차례로 따진다. 탑승 시각을 약속할 때 정한 차량은 갈 수 있는 한 바꾸지 않는다 */
    private Free plan(Mission m, List<String> ids) {
        List<Free> cars = new ArrayList<>();
        for (String id : ids) {
            Agent a = fleet.agent(id);
            VehicleState v = fleet.state(id);
            if (a == null || v == null || v.faulted() || v.mode() == VehicleState.Mode.HELD) continue;
            Free f = new Free();
            f.agent = a;
            f.at = now;
            f.x = v.x();
            f.y = v.y();
            for (Mission o : missions.values()) {
                if (o.state.isFinal()) continue;
                for (Task t : o.tasks) if (id.equals(t.agentId) && !t.state.isFinal()) run(f, withHome(t.steps.subList(t.progress, t.steps.size()), a));
                // 승객이 제때 타지 않고 있으면 끝까지 기다릴 것으로 본다
                if (o.call != null && o.call.arrivedAt != null && o.call.boardedAt == null && id.equals(o.tasks.getFirst().agentId) && now.isAfter(o.call.arrivedAt.plus(BOARDING)) && now.isBefore(waitsUntil(o))) f.at = f.at.plus(Duration.between(now, waitsUntil(o)));
            }
            cars.add(f);
        }
        for (Mission o : missions.values()) {
            if (o == m) break;
            if (o.call == null || o.state.isFinal() || o.held || o.tasks.getFirst().agentId != null) continue;
            if (o.call.reservedAt != null && o.call.reservedAt.isAfter(now.plus(SOON))) continue;
            Free f = promised(cars, o);
            if (f != null) for (Task t : o.tasks) run(f, t.steps);
        }
        return promised(cars, m);
    }

    /** 약속할 때 정한 차량. 고장 등으로 갈 수 없으면 가장 빨리 갈 차량. 매번 새로 고르면 몇 초 차이로 차례가 뒤바뀌어 다른 호출의 약속이 깨진다 */
    private Free promised(List<Free> cars, Mission m) {
        Free kept = soonest(cars.stream().filter(f -> f.agent.id().equals(m.call.plannedAgent)).toList(), m);
        return kept != null ? kept : soonest(cars, m);
    }

    private Free soonest(List<Free> cars, Mission m) {
        return cars.stream().filter(f -> FleetRegistry.unfit(f.agent, FleetRegistry.need(m, m.tasks.getFirst())) == null
                && fleet.state(f.agent.id()).batteryPct() >= m.tasks.getFirst().minBatteryPct).min(Comparator.comparing(f -> arrive(f, m))).orElse(null);
    }

    private Instant arrive(Free f, Mission m) {
        List<Step> s = m.tasks.getFirst().steps;
        return travel.finish(f.at, f.x, f.y, s, 0, s.size(), f.agent);
    }

    private void run(Free f, List<Step> steps) {
        f.at = travel.finish(f.at, f.x, f.y, steps, 0, steps.size(), f.agent);
        for (Step s : steps) {
            if (s.type() != Step.Type.MOVE) continue;
            f.x = s.x();
            f.y = s.y();
        }
    }

    /** 가고 있는 곳(탑승지, 태운 뒤에는 하차지)에 도착할 시각. 서 있거나 차량을 정하지 않았으면 null */
    private Instant callEta(Mission m) {
        Task t = m.tasks.stream().filter(x -> !x.state.isFinal()).findFirst().orElse(null);
        if (t == null || t.agentId == null) return null;
        VehicleState v = fleet.state(t.agentId);
        if (v == null || v.faulted() || t.steps.subList(t.progress, t.steps.size()).stream().noneMatch(s -> s.type() == Step.Type.MOVE)) return null;
        return travel.finish(now, v.x(), v.y(), t.steps, t.progress, t.steps.size(), fleet.agent(t.agentId));
    }

    private void callRisk(Mission m) {
        Call c = m.call;
        if (c.riskNotified || c.result != null || c.boardedAt != null) return;
        Task t = m.tasks.stream().filter(x -> !x.state.isFinal()).findFirst().orElse(null);
        if (t == null || t != m.tasks.getFirst()) return; // 이미 도착해서 태우는 중
        Instant eta = callEta(m);
        long late = Duration.between(c.deadline, eta == null ? now : eta).toSeconds();
        if (late <= m.toleranceSec) return;
        c.riskNotified = true;
        dirty.add(m);
        event("deadlineRisk", WARN, m, t, t.agentId, m.title + ": 탑승이 예정보다 약 " + Math.round(late / 60.0) + "분 늦을 것으로 예상");
        exception(m, "deadlineRisk", t);
    }

    /** 배송은 전달을 마칠 시각, 호출은 지금 가고 있는 곳에 도착할 시각. 이미 끝났거나 알 수 없으면 null. 로봇을 기다리는 배송은 바로 출발한다고 보고 어림한다. */
    public Instant eta(Mission m) {
        if (m.call != null) return callEta(m);
        Delivery d = m.delivery;
        if (d.result != null || d.returning || LockerDesk.awaitingDeposit(m)) return null;
        if (m.relay != null) return relayEta(m);
        String on = m.tasks.stream().filter(t -> !t.state.isFinal() && t.agentId != null).map(t -> t.agentId).findFirst().orElse(null);
        if (loads.shared(on)) return fleet.state(on).faulted() ? null : loads.eta(m, on);
        List<Step> left = new ArrayList<>();
        Agent a = null;
        for (Task t : m.tasks) {
            if (t.state.isFinal()) continue;
            if (a == null) a = fleet.agent(t.agentId == null ? m.allowedAgents.getFirst() : t.agentId);
            for (Step s : t.steps.subList(t.progress, t.steps.size())) {
                left.add(s);
                if (delivers(s)) {
                    VehicleState v = a == null ? null : fleet.state(a.id());
                    if (v == null || v.faulted()) return null;
                    return travel.finish(now, v.x(), v.y(), left, 0, left.size(), a);
                }
            }
        }
        return null;
    }

    private void deliveryRisk(Mission m) {
        Delivery d = m.delivery;
        Task t = m.tasks.stream().filter(x -> !x.state.isFinal()).findFirst().orElse(null);
        if (t == null || d.riskNotified || d.returning || dropped(m) || d.result != null || !called(m)) return;
        if (m.relay != null) { // 앞뒤 차량의 일이 얽혀 있어 임무 전체를 어림한다
            Instant eta = relayEta(m);
            if (eta != null && Duration.between(d.deadline, eta).toSeconds() > RELAY_TOLERANCE_SEC) late(m, t, Duration.between(d.deadline, eta).toSeconds());
            return;
        }
        // 화물을 싣거나 건네는 중에는 남은 시간을 모르므로 기한이 실제로 지났을 때만 늦은 것으로 본다
        boolean moving = t.agentId == null || t.parked || t.state == TaskState.RUNNING && t.progress < t.steps.size() && t.steps.get(t.progress).type() == Step.Type.MOVE;
        Instant eta = moving ? eta(m) : now;
        if (eta == null) return;
        long late = Duration.between(d.deadline, eta).toSeconds();
        if (late > m.toleranceSec) late(m, t, late);
    }

    private void late(Mission m, Task t, long late) {
        m.delivery.riskNotified = true;
        dirty.add(m);
        event("deadlineRisk", WARN, m, t, t.agentId, m.title + ": 기한보다 약 " + Math.max(1, Math.round(late / 60.0)) + "분 늦을 것으로 예상");
        exception(m, "deadlineRisk", t);
    }

    /** 태스크와, 같은 차량이 이어서 할 태스크에 차량을 정한다. */
    private void give(Mission m, Task t, Agent a) {
        for (Task o : m.slot(t.slot)) {
            if (o.state.isFinal() || (o != t && o.sameAgentAs == null)) continue;
            o.agentId = a.id();
            o.steps = new ArrayList<>(withHome(withoutDoneVias(m, o.steps), a));
            for (Step s : o.steps) if (s.contact() != null && m.contacts.containsKey(s.contact())) m.contacts.get(s.contact()).anew(); // 새 차량에서 처음부터 다시 확인한다
        }
        for (Trip x : m.trips) if (x.slot == t.slot && x.state == TripState.PLANNED) x.agentId = a.id();
        if (m.delivery != null && m.delivery.pbv) m.delivery.compartment = loads.compartment(a.id(), m);
        dirty.add(m);
    }

    private static List<Step> withHome(List<Step> steps, Agent a) {
        return steps.stream().map(s -> s.home() ? s.at(a.homeX(), a.homeY()) : s).toList();
    }

    /** 차량을 정한 요청을 시작한다. 다른 배송을 싣고 있는 PBV이면 차례가 될 때까지 기다린다. */
    private void begin(Mission m, Task t) {
        if (!loads.shared(t.agentId)) {
            start(m, t);
            return;
        }
        t.parked = true;
        dirty.add(m);
        rearrange(t.agentId);
        event("taskAssigned", INFO, m, t, t.agentId, t.title + "에 " + t.agentId + " 할당. 다른 배송과 함께 싣고 " + m.delivery.compartment + "번 구획을 씀");
        Instant at = eta(m);
        tell(m, t, t.agentId + "가 배차됨" + (at == null ? "" : ". " + hm(at) + "쯤 전달"));
    }

    /** 함께 실은 배송이 바뀌었으므로 들를 순서를 다시 정한다. 가던 곳보다 먼저 들를 곳이 생기면 다음 처리에서 그리로 돌린다. */
    private void rearrange(String agentId) {
        Mission m = agentId == null ? null : loads.detour(agentId);
        if (m == null) return;
        park(m, Loads.active(m));
    }

    private void park(Mission m, Task t) {
        t.state = TaskState.WAITING;
        t.parked = true;
        dirty.add(m);
    }

    /** 할 일이 바뀐 차량에 새 주문을 보낸다. 다른 배송도 싣고 있으면 들를 순서부터 다시 정한다. */
    private void again(Mission m, Task t) {
        if (loads.shared(t.agentId)) {
            park(m, t);
            rearrange(t.agentId);
        } else if (t.state == TaskState.WAITING) start(m, t);
        else newOrder(t);
    }

    /** 이 임무가 차량에 보낸 주문을 거둔다. 함께 실은 다른 배송의 주문이면 그대로 둔다. */
    private void halt(Mission m, String agentId) {
        if (!loads.driven(agentId, m)) link.command(agentId, VehicleLink.Command.CANCEL_ORDER);
        loads.changed(agentId);
    }

    private void start(Mission m, Task t) {
        boolean told = t.parked;
        t.parked = false;
        t.state = TaskState.ASSIGNED;
        dirty.add(m);
        if (!t.syncWith.isEmpty()) t.steps = new ArrayList<>(t.steps.stream().map(s -> s.with(partner(m, m.task(t.syncWith.getFirst())))).toList());
        if (t.sameAgentAs == null && m.relay == null && !told) event("taskAssigned", INFO, m, t, t.agentId, t.title + "에 " + t.agentId + " 할당");
        newOrder(t);
        if (m.request() != null && m.relay == null && t == m.tasks.getFirst() && !m.cancelled && !told) {
            Instant at = m.call != null ? callEta(m) : eta(m);
            tell(m, t, t.agentId + "가 배차됨" + (at == null ? "" : m.call != null ? ". " + hm(at) + "쯤 도착" : ". " + hm(at) + "쯤 전달"));
        }
    }

    /** 함께 할 상대 차량. 노선 운행편의 일이면 지금 정류장에 서 있는 PBV */
    private String partner(Mission m, Task with) {
        return with.ride ? rides.here(m, with) : with.agentId;
    }

    /** 요청을 받고도 아직 차량을 보내지 못했음을 고객에게 한 번 알린다. */
    private void waits(Mission m) {
        if (m.request().waitNotified) return;
        m.request().waitNotified = true;
        dirty.add(m);
        tell(m, null, "지금 보낼 수 있는 " + (m.relay == null ? "로봇" : "차량") + "이 없어 기다리는 중. 나는 대로 보내고, " + hm(m.request().deadline) + "까지 보내지 못하면 끝냅니다");
    }

    private void newOrder(Task t) {
        t.orderSeq++;
        send(t);
    }

    private void send(Task t) {
        Mission m = missions.values().stream().filter(x -> x.tasks.contains(t)).findFirst().orElseThrow();
        t.orderId = m.id + "/" + t.id + "/" + t.orderSeq;
        Map<String, Order.Proof> proofs = new HashMap<>();
        for (Step s : t.steps.subList(t.progress, t.steps.size())) {
            Contact c = s.contact() == null ? null : m.contacts.get(s.contact());
            if (c == null) continue;
            c.restart();
            if (c.code != null) proofs.put(s.contact(), Order.Proof.of(c.method, m.id + "/" + s.contact() + "/", c.code));
        }
        link.send(new Order(t.orderId, t.agentId, List.copyOf(t.steps), t.progress, proofs));
    }

    // ---------- 노선 운행편 ----------

    /**
     * 운행편이 지금 어디까지 갔는지. 정류장은 운행편 안의 순서(RouteMissionPlanner.Visit.no)로 가리킨다.
     *
     * @param at       차량이 서 있는 정류장. 달리는 중이거나 아직 첫 정류장에 오지 않았으면 -1
     * @param open     그 정류장에서 문이 열려 있는지
     * @param departed 떠난 정류장 수
     */
    public record RunStatus(Mission mission, Trip trip, String agentId, int at, boolean open, int departed) {}

    private record Leg(Task task, List<Integer> stops) {}

    /** 회차를 맡은 태스크와, 정류장마다 그곳으로 가는 단계의 번호 */
    private static Leg leg(Mission m, Trip x) {
        for (Task t : m.tasks) {
            if (t.slot != x.slot) continue;
            List<Integer> stops = new ArrayList<>();
            for (int i = 0; i < t.steps.size(); i++) {
                Step s = t.steps.get(i);
                if (s.trip() != null && s.trip() == x.index && s.type() == Step.Type.MOVE && s.stopId() != null) stops.add(i);
            }
            if (!stops.isEmpty()) return new Leg(t, stops);
        }
        return null;
    }

    /** 이 운행편의 진행. 맡은 임무가 없으면 null */
    public RunStatus run(String key) {
        RunStatus out = null;
        for (Mission m : missions.values()) {
            for (Trip x : m.trips) if (key.equals(x.key) && !x.released) out = status(m, x); // 차량을 바꾸면 나중 임무가 맡는다
        }
        return out;
    }

    public static RunStatus status(Mission m, Trip x) {
        Leg g = leg(m, x);
        if (g == null) return new RunStatus(m, x, x.agentId, -1, false, 0);
        int at = -1, departed = 0;
        boolean open = false;
        for (int v = 0; v < g.stops.size(); v++) {
            int from = g.stops.get(v), i = from + 1;
            while (i < g.task.steps.size() && g.task.steps.get(i).type() != Step.Type.MOVE) i++;
            if (g.task.progress >= i) {
                departed = v + 1;
            } else if (g.task.progress > from) {
                at = v;
                for (int k = from + 1; k <= g.task.progress; k++) {
                    if (k < g.task.progress && g.task.steps.get(k).type() == Step.Type.OPEN_DOOR) open = true;
                    if (g.task.steps.get(k).type() == Step.Type.CLOSE_DOOR) open = false;
                }
            }
        }
        return new RunStatus(m, x, x.agentId, at, open, x.state == TripState.COMPLETED ? g.stops.size() : departed);
    }

    /** 운행편이 한 정류장에서 문을 여닫은 정도. CLOSED는 닫기 시작했거나 이미 떠났거나 들르지 않게 된 것 */
    enum Doors { BEFORE, OPEN, CLOSED }

    Doors doors(String key, int visit) {
        RunStatus s = run(key);
        if (s == null || visit < s.departed || s.trip.state != TripState.PLANNED && s.trip.state != TripState.RUNNING) return Doors.CLOSED;
        if (visit > s.at) return Doors.BEFORE;
        if (s.open) return Doors.OPEN;
        Leg g = leg(s.mission, s.trip);
        List<Step> steps = g.task.steps;
        for (int i = g.stops.get(visit); i <= g.task.progress && i < steps.size(); i++) if (steps.get(i).type() == Step.Type.CLOSE_DOOR) return Doors.CLOSED;
        return Doors.BEFORE;
    }

    /** 운행편이 이 정류장에서 문을 열고 머무르기로 한 시간(초) */
    int dwell(String key, int visit) {
        RunStatus s = run(key);
        Leg g = s == null ? null : leg(s.mission, s.trip);
        if (g == null || visit >= g.stops.size()) return 0;
        for (int i = g.stops.get(visit) + 1; i < g.task.steps.size() && g.task.steps.get(i).type() != Step.Type.MOVE; i++) if (g.task.steps.get(i).type() == Step.Type.DWELL) return g.task.steps.get(i).seconds();
        return 0;
    }

    /** 운행편의 승객에게 보낼 알림. onboard: 타고 있는 승객에게만 */
    public record RunNotice(String key, boolean onboard, String text) {}

    public List<RunNotice> runNotices() {
        List<RunNotice> out = List.copyOf(runNotices);
        runNotices.clear();
        return out;
    }

    /** 이 차량이 운행하거나 첫 정류장에서 기다리는 운행편. 없으면 null */
    public RunStatus currentRun(String agentId) {
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) {
                if (!agentId.equals(t.agentId) || t.state.isFinal() || t.progress >= t.steps.size()) continue;
                Integer no = t.steps.get(t.progress).trip();
                Trip x = no == null ? null : m.trip(no);
                if (x != null && (x.state == TripState.RUNNING || x.state == TripState.PLANNED)) return status(m, x);
            }
        }
        return null;
    }

    private static RuleRun failing(Mission m, Task t) {
        return m.rules.stream().filter(r -> "agentFailure".equals(r.event) && m.task(r.taskId).slot == t.slot).findFirst().orElse(null);
    }

    /** 장애나 보류로 멈춘 운행편과, 관제 관리자가 고른 처분. chooseBy: 이때까지 고르지 않으면 대체편을 낸다 */
    public record Stopped(RunStatus run, Disposition choice, Instant chooseBy) {}

    /** 이 차량이 장애나 보류로 멈춰 세운 운행편. 정할 것이 없으면 null */
    public Stopped stopped(Incident i) {
        RunStatus s = currentRun(i.agentId);
        if (s == null || !i.fault() && !i.hold()) return null;
        RuleRun r = failing(s.mission, leg(s.mission, s.trip).task);
        return r == null && i.fault() ? null : new Stopped(s, r == null ? null : r.choice, r == null ? null : r.chooseBy);
    }

    /** 장애나 보류로 멈춘 운행편을 관제 관리자가 고른 대로 한다. */
    private void dispose(Incident i, Disposition choice) {
        RunStatus s = currentRun(i.agentId);
        if (s == null) throw new IllegalArgumentException("운행하던 운행편이 없습니다");
        Leg g = leg(s.mission, s.trip);
        RuleRun r = failing(s.mission, g.task);
        if (r == null && i.fault()) throw new IllegalArgumentException("이미 정했습니다");
        event("dispositionChosen", INFO, s.mission, g.task, i.agentId, s.trip.label() + " 처분: " + switch (choice) {
            case CONTINUE -> "계속. 풀리면 이어서 운행함";
            case CANCEL -> "결행";
            case REPLACE -> "대체편. 다른 차량이 이어서 운행함";
        });
        i.proposed = true;
        incidents.save(i);
        dirty.add(s.mission);
        if (r == null) {
            if (choice == Disposition.CONTINUE) return;
            if (choice == Disposition.CANCEL) {
                cancelRun(s.trip.key, "출발 보류로 결행함");
                return;
            }
            r = new RuleRun(); // 고장 났을 때처럼 다른 차량이 이어받는다
            r.event = "agentFailure";
            r.taskId = g.task.id;
            r.agentId = i.agentId;
            r.choice = choice;
            s.mission.rules.add(r);
            runRules(s.mission, r);
            return;
        }
        r.choice = choice;
        r.reassignUntil = now.plus(REPLACING);
        runNotices.add(new RunNotice(s.trip.key, false, switch (choice) {
            case CONTINUE -> "차량을 고치는 대로 이어서 운행합니다";
            case CANCEL -> "운행을 마칠 수 없어 결행합니다";
            case REPLACE -> "다른 차량이 와서 이어서 운행합니다";
        }));
        retryReassign(s.mission, r);
    }

    /** 고장 난 차량에 승객이 있으면 대신 온 차량이 먼저 그곳에 들러 태운다. */
    private void pickUp(Task t, String from, Step next) {
        VehicleState v = fleet.state(from);
        if (v == null || v.passengers() == null || v.passengers() == 0 || next.x() == null || Math.hypot(v.x() - next.x(), v.y() - next.y()) < BAY_M) return;
        t.steps = new ArrayList<>(t.steps);
        t.steps.addAll(t.progress, List.of(Step.move(v.x(), v.y(), "승객이 기다리는 곳", null, next.maxSpeedKph(), next.trip()), Step.act(Step.Type.OPEN_DOOR, null, null, next.trip()),
                Step.act(Step.Type.DWELL, LET_OFF_SEC, null, next.trip()), Step.act(Step.Type.CLOSE_DOOR, null, null, next.trip())));
    }

    /** 관제 관리자가 이 차량을 다음 출발 시각에 떠나보내지 않는다. 현장 조치를 마치거나 관제 관리자가 풀 때까지다. */
    public void holdDeparture(String agentId, String reason) {
        RunStatus s = currentRun(agentId);
        if (s == null) throw new IllegalArgumentException("운행 중인 운행편이 없는 차량입니다");
        if (reason == null || reason.isBlank() || reason.length() > 100) throw new IllegalArgumentException("보류하는 까닭을 100자 안으로 넣어 주세요");
        if (incidents.of(agentId) != null) throw new IllegalArgumentException("이미 처리 중인 장애나 이상 상황이 있습니다");
        held(incidents.report(agentId, "orderHold", agentId + " 출발을 보류함: " + reason.strip(), null, null), reason.strip());
    }

    /** 출발을 보류했음을 승객에게 알린다. */
    void held(Incident i, String why) {
        RunStatus s = currentRun(i.agentId);
        if (s != null) runNotices.add(new RunNotice(s.trip.key, false, "출발이 늦어지고 있습니다. 다시 떠나면 도착 예상을 알려 드립니다"));
    }

    /** 운행편을 결행한다. 운행 중이면 타고 있는 승객을 지금 있는 정류장이나 다음 정류장에서 내려 준다. */
    public void cancelRun(String key, String why) {
        RunStatus s = key == null ? null : run(key);
        if (s == null || s.trip.state != TripState.PLANNED && s.trip.state != TripState.RUNNING) throw new IllegalArgumentException("이미 끝났거나 없는 운행편입니다");
        Mission m = s.mission;
        Trip x = s.trip;
        Leg g = leg(m, x);
        RuleRun r = g == null ? null : failing(m, g.task);
        if (r != null && x.state == TripState.RUNNING) {
            r.choice = Disposition.CANCEL;
            r.reassignUntil = now;
            retryReassign(m, r);
            return;
        }
        drop(s, x.state == TripState.RUNNING ? TripState.INTERRUPTED : TripState.CANCELLED);
        event("runCancelled", WARN, m, null, x.agentId, x.label() + " 결행: " + why);
        finishIfEmpty(m, why);
    }

    /** 운행편의 남은 단계를 맡은 차량에서 뺀다. */
    private void drop(RunStatus s, TripState to) {
        Mission m = s.mission;
        Trip x = s.trip;
        x.state = to;
        dirty.add(m);
        Leg g = leg(m, x);
        if (g == null || g.task.state.isFinal()) return;
        Task t = g.task;
        List<Step> steps = new ArrayList<>(t.steps.subList(0, t.progress));
        int i = t.progress;
        boolean stopped = s.at >= 0 && i < t.steps.size() && t.steps.get(i).trip() != null && t.steps.get(i).trip() == x.index && t.steps.get(i).type() != Step.Type.OPEN_DOOR;
        if (s.at < 0 && s.departed > 0) { // 달리는 중이면 다음 정류장까지는 간다
            for (; i < t.steps.size(); i++) {
                Step n = t.steps.get(i);
                if (n.type() == Step.Type.MOVE) steps.add(n.withMark(null));
                if (n.type() == Step.Type.MOVE && n.stopId() != null) break;
            }
            stopped = true;
        }
        if (stopped) steps.addAll(List.of(Step.act(Step.Type.OPEN_DOOR, null, null, x.index), Step.act(Step.Type.DWELL, s.departed > 0 ? LET_OFF_SEC : SHORT_DWELL_SEC, null, x.index), Step.act(Step.Type.CLOSE_DOOR, null, null, x.index)));
        for (int k = t.progress; k < t.steps.size(); k++) if (t.steps.get(k).trip() == null || t.steps.get(k).trip() != x.index) steps.add(t.steps.get(k));
        t.steps = steps;
        if (t.state != TaskState.WAITING) newOrder(t);
    }

    /** 운행할 회차가 하나도 남지 않은 채 떠나지도 않았으면 임무를 끝내고 차량을 돌려보낸다. */
    private void finishIfEmpty(Mission m, String why) {
        if (m.trips.stream().allMatch(t -> t.state == TripState.CANCELLED) && !m.state.isFinal()) cancel(m, "missionEmpty", INFO, "남은 회차가 없어 끝냄 (" + why + ")");
        else derive(m);
    }

    /** 차량을 바꾸려고 떠나지 않은 운행편을 내려놓는다. 이어서 새 임무가 맡는다. */
    public void handOver(String key) {
        RunStatus s = run(key);
        s.trip.released = true;
        drop(s, TripState.CANCELLED);
        finishIfEmpty(s.mission, "차량 교체");
    }

    /** 이 차량이 노선 임무 m을 맡아 첫 출발 시각까지 갈 수 없으면 그 까닭. 갈 수 있으면 null */
    public String unable(Mission m, String agentId) {
        for (Mission o : missions.values()) if (o.extra && !o.state.isFinal() && o.allowedAgents.contains(agentId)) return o.trips.getFirst().label() + "를 맡기로 함";
        Task first = m.tasks.getFirst();
        var c = fleet.candidates(List.of(agentId), FleetRegistry.need(m, first), this::busy);
        if (c.agents().isEmpty()) return c.rejected().get(agentId);
        Agent a = c.agents().getFirst();
        VehicleState v = fleet.state(agentId);
        Instant at = travel.finish(now, v.x(), v.y(), withHome(first.steps, a), 0, first.steps.size(), a);
        return at.isAfter(m.startAt) ? "첫 정류장에 " + hm(at) + "에야 도착" : null;
    }

    /** 첫 정류장에 닿은 차량은 고정노선으로, 운행을 마친 차량은 수요응답형으로 운용 형태를 바꾸게 한다. */
    private void forms() {
        for (VehicleState v : List.copyOf(fleet.states())) {
            if (v.form() == null || v.faulted()) continue;
            RunStatus s = runAt(v.agentId());
            VehicleState.Form want = s != null || v.form() == VehicleState.Form.ROUTE && currentRun(v.agentId()) != null ? VehicleState.Form.ROUTE : VehicleState.Form.DEMAND;
            Ask asked = formAsks.get(v.agentId());
            if (v.form() == want) {
                if (asked != null && asked.want == want) event("formChanged", INFO, s == null ? null : s.mission, null, v.agentId(), v.agentId() + " 운용 형태: " + (want == VehicleState.Form.ROUTE ? "고정노선" : "수요응답형"));
                formAsks.remove(v.agentId());
                continue;
            }
            if (asked != null && asked.want == want && asked.at.plus(FORM_ANSWER).isAfter(now)) continue;
            int times = asked != null && asked.want == want ? asked.times + 1 : 1;
            if (times == 4) event("formSilent", ALERT, s == null ? null : s.mission, null, v.agentId(), v.agentId() + "가 운용 형태를 바꾸지 않음. 확인 필요");
            formAsks.put(v.agentId(), new Ask(want, now, times));
            link.command(v.agentId(), want == VehicleState.Form.ROUTE ? VehicleLink.Command.TO_ROUTE : VehicleLink.Command.TO_DEMAND);
        }
    }

    private record Ask(VehicleState.Form want, Instant at, int times) {}

    /** 이 차량이 지금 서 있는 정류장의 운행편. 정류장에 서 있지 않으면 null */
    public RunStatus runAt(String agentId) {
        for (Mission m : missions.values()) {
            if (m.state.isFinal()) continue;
            for (Task t : m.tasks) {
                if (!agentId.equals(t.agentId) || t.state != TaskState.RUNNING || t.progress >= t.steps.size() || t.steps.get(t.progress).trip() == null) continue;
                RunStatus s = status(m, m.trip(t.steps.get(t.progress).trip()));
                return s.at < 0 ? null : s;
            }
        }
        return null;
    }

    /** 운행편이 이 정류장에 닿을 때. 차량이 아직 그 운행편을 맡아 움직이지 않으면 null */
    public Instant arrival(String key, int visit) {
        RunStatus r = run(key);
        Leg g = r == null ? null : leg(r.mission, r.trip);
        if (g == null || visit >= g.stops.size() || g.task.state != TaskState.RUNNING || g.task.progress > g.stops.get(visit)) return null;
        VehicleState s = fleet.state(g.task.agentId);
        return s == null || s.faulted() ? null : travel.finish(now, s.x(), s.y(), g.task.steps, g.task.progress, g.stops.get(visit) + 1, fleet.agent(g.task.agentId));
    }

    /** 문을 닫고 기다리는 차량에 시각표의 출발 시각이 되면 떠나라고 한다. 늦었으면 다음 정류장에서 머무르는 시간을 줄여 시각표를 따라잡게 한다. */
    private void depart(Mission m) {
        if (m.trips.isEmpty()) return;
        for (Task t : m.tasks) {
            if (t.state != TaskState.RUNNING || t.progress >= t.steps.size()) continue;
            Step s = t.steps.get(t.progress);
            VehicleState v = fleet.state(t.agentId);
            if (s.type() != Step.Type.WAIT_DEPART || s.until().isAfter(now) || v == null || v.faulted() || !t.orderId.equals(v.orderId()) || v.stepIndex() != t.progress || incidents.holds(t.agentId) || incidents.ordered(t.agentId)
                    || v.form() == VehicleState.Form.DEMAND || failing(m, t) != null) continue;
            if (Duration.between(s.until(), now).compareTo(HURRY) >= 0 && hurry(t, s.trip())) {
                dirty.add(m);
                newOrder(t);
            }
            if (v.passengers() != null && v.passengers() > fleet.agent(t.agentId).passengerCapacity()) // 출발은 막지 않는다
                event("overCapacity", WARN, m, t, t.agentId, t.agentId + " 정원 초과: " + v.passengers() + "명이 탐 (정원 " + fleet.agent(t.agentId).passengerCapacity() + "명)");
            link.command(t.agentId, VehicleLink.Command.DEPART);
        }
    }

    /** 이 회차의 다음 정차 시간을 줄인다. 이미 줄였거나 남은 정차가 없으면 false */
    private static boolean hurry(Task t, int trip) {
        for (int i = t.progress; i < t.steps.size(); i++) {
            Step s = t.steps.get(i);
            if (s.type() != Step.Type.DWELL || s.trip() == null || s.trip() != trip) continue;
            if (s.seconds() <= SHORT_DWELL_SEC) return false;
            t.steps = new ArrayList<>(t.steps);
            t.steps.set(i, s.seconds(SHORT_DWELL_SEC));
            return true;
        }
        return false;
    }

    /** 다음 출발 시각에 늦을 것 같으면 회차마다 한 번 예외 규칙을 실행한다. */
    private void risk(Mission m) {
        if (m.delivery != null) {
            deliveryRisk(m);
            return;
        }
        if (m.call != null) {
            callRisk(m);
            return;
        }
        for (Task t : m.tasks) {
            if (t.state != TaskState.RUNNING) continue;
            VehicleState s = fleet.state(t.agentId);
            if (s == null || s.faulted()) continue;
            int until = -1;
            for (int i = t.progress; i < t.steps.size(); i++) {
                if (t.steps.get(i).type() == Step.Type.WAIT_DEPART) {
                    until = i;
                    break;
                }
            }
            if (until < 0) continue;
            Trip trip = m.trip(t.steps.get(until).trip());
            if (trip.riskNotified) continue;
            Instant eta = travel.finish(now, s.x(), s.y(), t.steps, t.progress, until, fleet.agent(t.agentId));
            long late = Duration.between(t.steps.get(until).until(), eta).toSeconds();
            if (late <= m.toleranceSec) continue;
            trip.riskNotified = true;
            dirty.add(m);
            event("deadlineRisk", WARN, m, t, t.agentId, trip.label() + "가 약 " + Math.round(late / 60.0) + "분 늦을 것으로 예상");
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
        List<Map<String, Object>> steps = m.exceptions.getOrDefault(r.event, List.of());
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
                case "escalate" -> event("escalated", ALERT, m, t, r.agentId, r.agentId + " 문제를 자동으로 해결하지 못함. "
                        + (m.delivery != null && m.delivery.loaded ? m.title + " 화물이 " + (m.relay == null ? "로봇" : m.relay.holder) + "에 실려 있음. 원격 재기동이나 현장 출동으로 고치거나, 현장에서 회수해야 함"
                        : m.call != null && m.call.stranded ? m.title + " 승객이 차량 안에 있으므로 바로 조치해야 함" : "운영자 확인 필요"));
                case "resume" -> link.command(r.agentId, VehicleLink.Command.RESUME);
                case "cancel" -> {
                    cancel(m, "operatorCancel", WARN, "운영자가 임무를 취소함");
                    return;
                }
                case "reassign" -> {
                    if (keepsCargo(m, r.agentId)) { // 화물이 갇혀 있으므로 고치거나 어떻게 할지 정할 때까지 기다린다
                        m.disposeFor = r.agentId;
                        ok = false;
                        break;
                    }
                    if (!canReassign(m, t)) {
                        killSlot(m, t.slot);
                        ok = false;
                        break;
                    }
                    int min = params.get("timeoutMin") instanceof Number n ? n.intValue() : 10;
                    r.reassignUntil = now.plus(Duration.ofMinutes(min));
                    if (r.choice == null && !m.trips.isEmpty() && m.trips.stream().anyMatch(x -> x.slot == t.slot && x.state == TripState.RUNNING)) { // 운행 중이던 운행편은 관제 관리자가 처분을 고른다
                        r.chooseBy = now.plus(CHOOSING);
                        event("disposition", ALERT, m, t, r.agentId, r.agentId + "가 운행하던 운행편을 어떻게 할지 정해 주세요 (계속, 결행, 대체편). " + hm(r.chooseBy) + "까지 고르지 않으면 대체편을 냄");
                        dirty.add(m);
                        return;
                    }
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
        if ("agentFailure".equals(r.event) && !t.state.isFinal() && r.agentId.equals(t.agentId) && m.disposeFor == null) {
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
        String type = "operator".equals(target) ? "noticeOperator" : "notice";
        if (m.delivery != null) {
            if (m.relay != null && "agentFailure".equals(r.event) && m.delivery.result == null && !cargoLeft(m, t.slot)) return; // 돌아가던 차량의 고장은 배송에 영향이 없다
            Instant eta = Boolean.TRUE.equals(params.get("includeEta")) ? eta(m) : null;
            String what = switch (m.delivery.result) {
                case FAILED -> m.title + " 배송을 마치지 못함";
                case DELIVERED, RETURNED, NO_SHOW, RECOVERED, ALIGHTED -> r.agentId + " 고장 (" + m.title + " 화물은 이미 내림)";
                case null -> dropped(m) ? r.agentId + " 고장 (" + m.title + " 화물은 이미 보관함에 넣음)" : m.title + ("agentFailure".equals(r.event) ? " " + (m.relay == null ? "로봇" : "차량") + " 고장으로 배송 지연" : " 배송 지연 예상");
            };
            if (dropped(m) && m.delivery.result != Result.RETURNED && "customer".equals(target)) return; // 이미 받은 고객에게는 알리지 않는다
            event(type, INFO, m, t, r.agentId, who + " 알림: " + what + (eta == null ? "" : ", 도착 예상 " + hm(eta)));
            return;
        }
        if (m.call != null) {
            if (m.call.stranded) return; // 어떻게 할지 고르라고 따로 알렸다
            Instant eta = Boolean.TRUE.equals(params.get("includeEta")) ? eta(m) : null;
            event(type, INFO, m, t, r.agentId, who + " 알림: " + m.title + ("agentFailure".equals(r.event) ? " 차량 고장. 대신할 차량을 찾는 중" : " 탑승 지연 예상") + (eta == null ? "" : ", 도착 예상 " + hm(eta)));
            return;
        }
        String what = "vehicleFault".equals(params.get("message")) ? r.agentId + " 고장으로 운행이 지연됨" : "agentFailure".equals(r.event) ? r.agentId + " 고장" : "운행 지연 예상";
        event(type, INFO, m, t, r.agentId, who + " 알림: " + what);
    }

    /** 남은 회차가 있어야 대신할 차량이 의미가 있다 (차고지로 돌아가는 길이면 회수만 하면 된다). */
    private static boolean canReassign(Mission m, Task t) {
        if (m.relay != null) return !t.state.isFinal() && m.delivery.result == null && cargoLeft(m, t.slot) && !engaged(m, t.agentId);
        // 화물을 실은 뒤에는 화물이 로봇 안에 갇히므로 다른 로봇이 대신할 수 없다 (템플릿의 onlyIfNotLoaded)
        if (m.delivery != null) return !t.state.isFinal() && !m.delivery.loaded && !dropped(m);
        if (m.call != null) return !t.state.isFinal() && m.call.result == null;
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
        if (m.relay != null) {
            retryRelay(m, r, t, ids);
            return;
        }
        if (m.request() != null) {
            retryRequest(m, r, t, ids);
            return;
        }
        if (r.choice == null && r.chooseBy != null) {
            if (r.chooseBy.isAfter(now)) return; // 관제 관리자가 고르기를 기다린다
            event("dispositionSilent", INFO, m, t, r.agentId, "처분을 고르지 않아 대체편을 냄");
            r.choice = Disposition.REPLACE;
            r.reassignUntil = now.plus(REPLACING);
        }
        if (r.choice == Disposition.CONTINUE) return;
        if (r.choice == Disposition.CANCEL) {
            link.command(r.agentId, VehicleLink.Command.CANCEL_ORDER);
            killSlot(m, t.slot);
            r.previousFailed = false; // 관제 관리자가 정한 것이다
            r.reassignUntil = null;
            r.next++;
            runRules(m, r);
            return;
        }
        int from = resumeIndex(t);
        Step next = t.steps.get(from);
        var c = fleet.candidates(ids, FleetRegistry.need(m, t), this::busy);
        Optional<Agent> pick = c.agents().isEmpty() ? Optional.empty()
                : choose(m, t, next.home() ? 0 : next.x(), next.home() ? 0 : next.y(), c);
        if (pick.isPresent() && !m.held) {
            link.command(r.agentId, VehicleLink.Command.CANCEL_ORDER);
            // 마지막 정류장에서 멈춰 건너뛰는 단계에 회차의 끝이 있으면 그 회차는 마친 것으로 본다
            for (int i = t.progress; i < from; i++) if (t.steps.get(i).mark() == Step.Mark.TRIP_END) stepDone(m, t, t.steps.get(i));
            t.progress = from;
            pickUp(t, r.agentId, next);
            give(m, t, pick.get());
            for (Trip x : m.trips) if (x.slot == t.slot && x.state == TripState.RUNNING) {
                x.agentId = pick.get().id();
                x.capacity = Math.min(x.capacity, pick.get().passengerCapacity());
            }
            event("reassigned", INFO, m, t, pick.get().id(), pick.get().id() + "가 " + r.agentId + "를 대신해 " + (next.label() == null ? "" : next.label() + "부터 ") + "이어서 운행");
            t.state = TaskState.ASSIGNED;
            newOrder(t);
            r.previousFailed = false;
        } else if (!now.isBefore(r.reassignUntil)) {
            giveUpReassign(m, r, t, c);
        } else {
            return;
        }
        r.reassignUntil = null;
        r.next++;
        runRules(m, r);
    }

    private void giveUpReassign(Mission m, RuleRun r, Task t, FleetRegistry.Candidates c) {
        if (m.delivery != null && m.delivery.transferFrom != null) { // 화물은 아직 고장 난 로봇에 있다
            event("transferFailed", ALERT, m, t, r.agentId, m.title + ": 화물을 옮겨 실을 로봇이 없음. 다른 방법을 정해야 함");
            m.disposeFor = m.delivery.transferFrom;
            m.delivery.loaded = true;
            m.delivery.transferFrom = null;
            r.previousFailed = true;
            return;
        }
        event("reassignFailed", WARN, m, t, r.agentId, r.agentId + "를 대신할 차량이 없음: " + c.rejected());
        killSlot(m, t.slot);
        r.previousFailed = true;
    }

    /** 요청 임무는 대체 차량이 처음부터 다시 한다. 승객이 타고 있었으면 고장 난 곳으로 가서 옮겨 태운다. */
    private void retryRequest(Mission m, RuleRun r, Task t, List<String> ids) {
        Task first = m.tasks.getFirst();
        var c = fleet.candidates(ids, FleetRegistry.need(m, first), id -> busy(id) && !loads.fits(m, id));
        VehicleState from = m.delivery == null || m.delivery.transferFrom == null ? null : fleet.state(m.delivery.transferFrom);
        if (m.call != null && m.call.stranded && m.call.choice != Mission.Choice.REASSIGN) return; // 승객이 갈아타기로 할 때까지 기다린다
        Optional<Agent> pick = m.held ? Optional.empty() : choose(m, first, from != null ? from.x() : first.steps.getFirst().x(), from != null ? from.y() : first.steps.getFirst().y(), c);
        if (pick.isPresent() && from != null) meetBroken(m, first, from);
        if (pick.isPresent()) {
            halt(m, r.agentId);
            m.request().soonNotified = false;
            if (m.call != null) m.call.arrivedAt = null;
            for (Task o : m.tasks) {
                o.state = TaskState.WAITING;
                o.progress = 0;
                o.parked = false;
                o.startedAt = o.endedAt = null;
            }
            give(m, first, pick.get());
            event("reassigned", INFO, m, first, pick.get().id(), pick.get().id() + "가 " + r.agentId + "를 대신해 " + m.title + "을 맡음");
            begin(m, first);
            if (from != null) tell(m, first, "로봇이 고장 나 " + pick.get().id() + "가 화물을 넘겨받으러 감");
            if (m.call != null) share(m, "차량이 고장 나 " + pick.get().id() + "가 대신 감, 도착 예상 " + hm(callEta(m)));
            if (m.call != null) tell(m, first, pick.get().id() + "가 대신 감, 도착 예상 " + hm(callEta(m)));
            r.previousFailed = false;
        } else if (!now.isBefore(r.reassignUntil)) {
            giveUpReassign(m, r, t, c);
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
        Delivery d = m.delivery;
        if (d != null && d.keepTrying && !d.loaded && d.transferFrom == null && !dropped(m)) { // 맡은 화물이 기다리고 있으므로 다시 찾는다
            for (Task t : m.tasks) {
                rewind(t);
                t.agentId = null;
            }
            for (Contact c : m.contacts.values()) if (c.device) c.anew();
            keepTrying(m);
            event("requeued", WARN, m, null, null, m.title + ": 대신할 로봇이 없어 나는 대로 다시 보냄");
            return;
        }
        boolean left = m.relay == null || cargoLeft(m, slot);
        for (Task t : m.slot(slot)) {
            if (t.state.isFinal()) continue;
            if (!left && t.steps.stream().anyMatch(s -> s.type().handlesCargo())) { // 화물은 이미 넘기고 문 닫는 일만 남았음
                finish(t, TaskState.COMPLETED);
                continue;
            }
            if (t.agentId != null) halt(m, t.agentId);
            finish(t, TaskState.FAILED);
            event("taskFailed", WARN, m, t, t.agentId, t.title + " 실패");
        }
        if (m.relay != null && m.delivery.result == null && left) abandon(m);
        if (m.relay == null && m.request() != null && m.request().result == null && !LockerDesk.open(m)) fail(m);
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
        if (s == TaskState.COMPLETED && t.agentId != null) freed.add(t.agentId);
        t.state = s;
        t.endedAt = now;
    }

    /** 임무 상태는 태스크 상태에서 정해진다. */
    private void derive(Mission m) {
        if (m.state.isFinal()) return;
        boolean done = m.tasks.stream().allMatch(t -> t.state.isFinal());
        if (done && m.rules.isEmpty() && !LockerDesk.open(m)) {
            for (Contact c : m.contacts.values()) flush(m, null, c); // 문이 닫히기 전에 고장 나 못 보낸 알림
            boolean any = m.request() != null ? m.request().result != Result.FAILED && m.request().result != Result.RECOVERED : m.trips.stream().anyMatch(t -> t.state == TripState.COMPLETED);
            state(m, m.cancelled && (any || recovering(m)) ? State.CANCELLED : !any ? State.FAILED : State.COMPLETED);
            if (m.cancelled && any) m.tasks.stream().map(t -> t.agentId).filter(a -> a != null && !fleet.state(a).faulted()).distinct().forEach(this::sendHome);
            if (m.call != null || m.delivery != null && m.delivery.pbv) leave(m);
            if (m.released) m.tasks.stream().map(t -> t.agentId).filter(a -> a != null && !fleet.state(a).faulted()).distinct().forEach(this::sendHome);
        } else if (m.held) {
            state(m, State.SUSPENDED);
        } else if (m.disposeFor != null || m.rules.stream().anyMatch(r -> r.reassignUntil != null)) {
            state(m, State.REPLANNING);
        } else if (m.tasks.stream().anyMatch(t -> t.state != TaskState.WAITING)) {
            state(m, State.RUNNING);
        }
    }

    /** 호출이나 화물 배송을 마친 PBV는 길에 서 있지 않고 거점으로 간다. 가는 길에도 새 호출을 받는다. */
    private void leave(Mission m) {
        String a = m.tasks.getFirst().agentId;
        VehicleState v = a == null ? null : fleet.state(a);
        if (v != null && !v.faulted()) sendHome(a);
    }

    private void state(Mission m, State s) {
        if (m.state == s) return;
        m.state = s;
        if (s.isFinal() && m.delivery != null) desk.drop(m);
        if (s.isFinal() && m.relay != null) rides.drop(m);
        dirty.add(m);
        long done = m.trips.stream().filter(t -> t.state == TripState.COMPLETED).count();
        String label = switch (s) {
            case CREATED -> "접수";
            case PLANNED -> "계획됨";
            case RUNNING -> "실행 중";
            case SUSPENDED -> "보류";
            case REPLANNING -> "재계획 중";
            case COMPLETED -> m.call != null ? m.call.result == Result.ALIGHTED ? "완료 (중간에 하차)" : m.call.result == Result.NO_SHOW ? "완료 (미탑승)" : "완료 (하차)" : m.delivery != null ? m.delivery.result == Result.DELIVERED ? "완료 (전달)" : m.delivery.result == Result.NO_SHOW ? "완료 (보내는 분이 나오지 않음)" : "완료 (반송)" : "완료 (" + m.trips.size() + "회 중 " + done + "회 운행)";
            case FAILED -> "실패";
            case CANCELLED -> "취소";
        };
        event("missionState", s == State.FAILED ? ALERT : INFO, m, null, null, m.title + ": " + label);
    }

    static String hm(Instant t) {
        return t.atZone(RouteMissionPlanner.KST).toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString();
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

    /** 배송의 안내는 배송로봇을 두고 쓴 말이라, 화물 PBV가 나르면 차량의 이름을 바꾼다. */
    private static String wording(Mission m, String text) {
        if (m == null || m.delivery == null || !m.delivery.pbv) return text;
        return text.replace("로봇 거점으로", "차고지로").replace("로봇 거점(으)로", "차고지로").replace("로봇 거점", "차고지").replace("로봇이", "PBV가").replace("로봇을", "PBV를").replace("로봇으로", "PBV로").replace("로봇", "PBV");
    }

    void event(String type, EventLog.Level level, Mission m, Task t, String agent, String msg) {
        msg = wording(m, msg);
        events.add(type, level, m == null ? null : m.id, t == null ? null : t.id, agent, msg);
    }
}
