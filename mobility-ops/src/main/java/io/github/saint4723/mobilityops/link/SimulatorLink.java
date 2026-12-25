package io.github.saint4723.mobilityops.link;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.road.RoadNetwork.Route;

/** 가상 차량과 가상 무인보관함. 주문의 단계를 차례로 수행하며 상태를 보고한다. 시간은 advance로만 간다. */
@Component
public class SimulatorLink implements VehicleLink, LockerLink, InfraLink {
    private final SimInfra infra = new SimInfra();
    private final SimLockers lockers = new SimLockers(id -> person(id));
    static final int DOOR_SEC = 5;
    /** 화물을 싣거나 옮기는 시간, 수령인이 인증하고 꺼내는 시간, 로봇이 PBV에 타거나 내리는 시간 */
    static final int CARGO_SEC = 60;
    /** 승객이 타는 데 걸리는 시간 */
    static final int BOARDING_SEC = 60;
    /** 접점에 닿은 뒤 사람이 코드를 넣기까지, 문이 열린 뒤 물품을 옮기고 마쳤다고 알리기까지 걸리는 시간 */
    static final int CODE_SEC = 15, HANDS_SEC = 25;
    /** 옮기는 것을 잊은 사람이 알림을 받고 옮기기까지, 덜 닫힌 문을 다시 닫기까지, 느린 사람이 마쳤다고 알리기까지 걸리는 시간 */
    static final int FORGOT_SEC = 300, AJAR_SEC = 240, SLOW_SEC = 330;

    /** 원격으로 다시 켜는 데 걸리는 시간 */
    static final int RESTART_SEC = 30;
    /** 오류 코드. 소프트웨어 장애는 다시 켜면 풀리고, 기계 장애는 사람이 가서 고쳐야 한다 */
    public static final String SOFTWARE = "SW-01", HARDWARE = "HW-01";

    /** 접점에서 사람이 하는 행동. FORGETS는 옮기지 않고 마쳤다고 알리는 것, LEAVES_OPEN은 문을 덜 닫는 것, SLOW는 옮기거나 타고 내리는 데 오래 걸리는 것, SENDER_ABSENT는 보내는 사람이 나오지 않는 것,
     *  STAFF_ABSENT와 STAFF_FORGETS는 노선 운행편에 싣고 내리는 현장요원이 나오지 않거나 옮기지 않고 마쳤다고 알리는 것 */
    public enum Person { NORMAL, ABSENT, FORGETS, LEAVES_OPEN, SENDER_ABSENT, STAFF_ABSENT, STAFF_FORGETS, SLOW }

    private static final class Vehicle {
        Agent agent;
        double x, y, battery = 100, speedKph;
        Order order;
        String lastOrderId;
        int step;
        double elapsed; // 지금 단계에서 지난 시간(초)
        boolean held, faulted;
        String ridingIn; // 타고 있는 PBV
        boolean jammed, doorStuck; // 문에 걸린 것이 있음, 그래서 닫지 못했음
        VehicleState.Form form;
        boolean go; // 정류장을 떠나라는 명령을 받음
        Integer passengers; // 승객용 차량이 센 탑승 인원
        Route route; // 지금 단계에서 가는 길
        int leg; // 다음에 닿을 점
        String code, diagnosis; // 장애의 오류 코드와 진단 정보
        double restarting; // 다시 켜는 데 남은 시간(초)
        Boolean restarted;
        boolean manual;
        Meeting meeting; // 지금 단계의 접점. 접점이 없는 단계이면 null
    }

    /** 접점에서 벌어지는 일. 시각은 모두 그 단계를 시작한 뒤 지난 시간(초)이다 */
    private static final class Meeting {
        final String key;
        boolean authenticated, closing;
        int wrong;
        double openAt = -1, closeAt = -1; // 여닫는 것이 끝날 때

        Meeting(String key) {
            this.key = key;
        }
    }

    private final Map<String, Vehicle> vehicles = new LinkedHashMap<>();
    private final Map<String, Double> cargos = new HashMap<>(); // 정류장에서 싣고 내리는 물품마다 지난 시간(초)
    private final Map<String, Person> people = new HashMap<>(); // 임무마다 접점에 나오는 사람
    private final PlatformProperties.Sim cfg;
    private final Travel travel;

    public SimulatorLink(PlatformProperties props, Travel travel) {
        this.cfg = props.sim();
        this.travel = travel;
    }

    /** 차량을 놓는다. 이미 있으면 등록 정보만 바꾼다. last가 있으면 그 상태에서 시작한다. */
    public void place(Agent a, VehicleState last) {
        Vehicle v = vehicles.get(a.id());
        if (v == null) {
            v = new Vehicle();
            if (a.passengerCapacity() > 0) v.form = VehicleState.Form.DEMAND;
            v.x = last == null ? a.homeX() : last.x();
            v.y = last == null ? a.homeY() : last.y();
            if (last != null) {
                v.battery = last.batteryPct();
                v.faulted = last.faulted();
                if (last.maintenance() != null) {
                    v.code = last.maintenance().code();
                    v.diagnosis = last.maintenance().diagnosis();
                    v.manual = last.maintenance().manual();
                }
                v.held = last.mode() == VehicleState.Mode.HELD;
                v.lastOrderId = last.orderId();
                v.step = last.stepIndex();
                v.ridingIn = last.ridingIn();
                v.passengers = last.passengers();
                if (last.form() != null) v.form = last.form();
            }
            vehicles.put(a.id(), v);
        }
        v.agent = a;
        v.route = null; // 길망이 바뀌었을 수 있다
    }

    /** 가상 차량인지 */
    public boolean has(String agentId) {
        return vehicles.containsKey(agentId);
    }

    @Override
    public boolean linked(String lockerId) {
        return lockers.linked(lockerId);
    }

    @Override
    public void expect(Access a) {
        lockers.expect(a);
    }

    @Override
    public void command(String accessId, LockerLink.Command c) {
        lockers.command(accessId, c);
    }

    @Override
    public VehicleState.Contact report(String accessId) {
        return lockers.report(accessId);
    }

    @Override
    public void forget(String accessId) {
        lockers.forget(accessId);
    }

    @Override
    public void cargo(Cargo c) {
        cargos.put(c.id(), 0.0);
    }

    @Override
    public VehicleState.Contact cargoReport(String id) {
        Double elapsed = cargos.get(id);
        if (elapsed == null) return null;
        int slash = id.indexOf('/');
        Person p = person(id.substring(0, slash));
        boolean declared = p != Person.STAFF_ABSENT && elapsed >= HANDS_SEC;
        return new VehicleState.Contact(id.substring(slash + 1), true, 0, true, declared ? "현장요원 앱" : null, declared && p != Person.STAFF_FORGETS, false);
    }

    @Override
    public void forgetCargo(String id) {
        cargos.remove(id);
    }

    /** 가상으로 움직일 무인보관함을 놓는다. */
    public void placeLockers(Set<String> ids) {
        lockers.place(ids);
    }

    /** 가상으로 움직일 이동형 인프라를 놓는다. */
    public void placeInfra(Set<String> ids) {
        infra.place(ids);
    }

    /** @param code 고장 낼 때의 오류 코드. 고치면 null */
    public void infraFault(String id, String code) {
        infra.fault(id, code);
    }

    @Override
    public InfraState infra(String id) {
        return infra.infra(id);
    }

    @Override
    public void command(String id, InfraCommand c) {
        infra.command(id, c);
    }

    private Person person(String missionId) {
        return people.getOrDefault(missionId, Person.NORMAL);
    }

    public void clear() {
        lockers.clear();
        infra.clear();
        cargos.clear();
        vehicles.clear();
        people.clear();
    }

    /** 이 임무의 받는 사람이나 승객이 어떻게 행동하는지. 직원은 늘 제대로 한다 */
    public void person(String missionId, Person p) {
        people.put(missionId, p);
    }

    /** 차량에 코드를 넣는다. 맞으면 true */
    public boolean enter(String agentId, String code) {
        Vehicle v = vehicles.get(agentId);
        if (v == null || v.meeting == null) throw new IllegalArgumentException("코드를 받는 중이 아닌 차량: " + agentId);
        Order.Proof p = v.order.proofs().get(v.meeting.key);
        if (p != null && p.matches(code)) v.meeting.authenticated = true;
        else v.meeting.wrong++;
        return v.meeting.authenticated;
    }

    /** 승객이나 물건에 걸려 문이 닫히지 않게 하거나, 걸린 것을 치운다. */
    public void jam(String agentId, boolean on) {
        Vehicle v = vehicles.get(agentId);
        if (v == null) throw new IllegalArgumentException("없는 차량: " + agentId);
        v.jammed = on;
        if (!on) v.doorStuck = false;
    }

    /** 차량의 감지기가 센 탑승 인원 */
    public void passengers(String agentId, int n) {
        Vehicle v = vehicles.get(agentId);
        if (v != null) v.passengers = n;
    }

    static int boardingSec(Step s) {
        return BOARDING_SEC + (s.contact() == null ? 0 : 2 * DOOR_SEC);
    }

    public void retain(Collection<String> ids) {
        vehicles.keySet().retainAll(ids);
    }

    @Override
    public void send(Order o) {
        Vehicle v = vehicles.get(o.agentId());
        if (v == null) throw new IllegalArgumentException("시뮬레이터에 없는 차량: " + o.agentId());
        v.order = o;
        v.lastOrderId = o.orderId();
        v.step = o.from();
        v.elapsed = 0;
        v.route = null;
        v.meeting = null;
        v.go = false;
    }

    /** 가상 차량은 플랫폼이 그만 기다리라고 할 때까지 기다리므로 할 일이 없다 */
    @Override
    public void waitUntil(String agentId, Instant until) {}

    @Override
    public void command(String agentId, VehicleLink.Command c) {
        Vehicle v = vehicles.get(agentId);
        if (v == null) return;
        switch (c) {
            case HOLD -> v.held = true;
            case RESUME -> {
                v.held = false;
                v.diagnosis = null;
            }
            case CANCEL_ORDER -> {
                v.order = null;
                v.meeting = null;
                v.held = false;
            }
            case DEPART -> v.go = true;
            case TO_ROUTE -> v.form = VehicleState.Form.ROUTE;
            case TO_DEMAND -> v.form = VehicleState.Form.DEMAND;
            case OPEN -> {
                if (v.meeting != null && v.meeting.openAt < 0) v.meeting.openAt = v.elapsed + DOOR_SEC;
            }
            case TRANSFER -> {
                if (v.meeting == null || v.meeting.openAt >= 0) return;
                v.meeting.openAt = v.elapsed + DOOR_SEC;
                v.meeting.closing = true;
                v.meeting.closeAt = v.meeting.openAt + HANDS_SEC + DOOR_SEC;
            }
            case STOP -> {
                v.held = true;
                v.diagnosis = v.code == null ? "이상 없음" : v.code.startsWith("SW") ? "주행 소프트웨어 응답 없음, 구동부 정상" : "구동부 이상";
            }
            case RESTART -> {
                v.restarting = RESTART_SEC;
                v.restarted = null;
            }
            case ALLOW_MANUAL -> v.manual = true;
            case END_MANUAL -> v.manual = false;
            case CLOSE -> {
                if (v.meeting == null || v.meeting.closing) return;
                v.meeting.closing = true;
                v.meeting.closeAt = v.elapsed + (person(v) == Person.LEAVES_OPEN ? AJAR_SEC : DOOR_SEC);
            }
        }
    }

    /** @param code 고장 낼 때의 오류 코드. 고치면 null */
    public void fault(String agentId, String code) {
        Vehicle v = vehicles.get(agentId);
        if (v == null) throw new IllegalArgumentException("없는 차량: " + agentId);
        v.faulted = code != null;
        v.code = code;
        v.diagnosis = null;
        v.restarted = null;
        v.restarting = 0;
        if (code == null) v.held = false;
    }

    public void advance(double sec, Instant now, StateListener out) {
        lockers.advance(sec);
        infra.advance(sec, now);
        cargos.replaceAll((id, elapsed) -> elapsed + sec);
        for (Vehicle v : vehicles.values()) {
            run(v, sec, now);
        }
        for (Vehicle v : vehicles.values()) {
            Vehicle carrier = v.ridingIn == null ? null : vehicles.get(v.ridingIn);
            if (carrier != null) {
                v.x = carrier.x;
                v.y = carrier.y;
            }
            out.onState(state(v, now));
        }
    }

    private void run(Vehicle v, double sec, Instant now) {
        v.speedKph = 0;
        if (v.restarting > 0) {
            v.restarting -= sec;
            if (v.restarting > 0) return;
            v.restarted = v.code == null || v.code.startsWith("SW");
            if (v.restarted) {
                v.faulted = false;
                v.code = v.diagnosis = null;
            }
            return;
        }
        if (v.faulted || v.held) return;
        if (v.doorStuck && v.order != null && v.order.steps().size() > v.step && v.order.steps().get(v.step).type() == Step.Type.MOVE) return; // 문이 열린 채로는 움직이지 않는다
        if (v.order == null) {
            if (Math.hypot(v.x - v.agent.homeX(), v.y - v.agent.homeY()) < 1) {
                v.battery = Math.min(100, v.battery + cfg.chargePctPerHour() * sec / 3600);
            }
            return;
        }
        double left = sec;
        while (v.order != null) {
            if (v.step >= v.order.steps().size()) {
                v.order = null;
                return;
            }
            Step s = v.order.steps().get(v.step);
            double used = s.contact() != null ? meet(v, s, left) : switch (s.type()) {
                case MOVE -> move(v, s, left);
                case DWELL, LET_OFF -> stay(v, s.seconds(), left);
                case OPEN_DOOR -> stay(v, DOOR_SEC, left);
                case CLOSE_DOOR -> (v.doorStuck = v.jammed) ? -1 : stay(v, DOOR_SEC, left);
                case LOAD, UNLOAD, DROP -> stay(v, CARGO_SEC, left);
                case GIVE, RECEIVE, BOARD, ALIGHT -> together(v, s, left);
                case WAIT_BOARDED -> rider(v) ? 0 : -1;
                case WAIT_ALIGHTED -> rider(v) ? -1 : 0;
                case HANDOVER -> stay(v, CARGO_SEC, left);
                case WAIT_PASSENGERS -> stay(v, BOARDING_SEC, left);
                case WAIT_UNTIL -> s.until().isAfter(now) ? -1 : 0;
                case WAIT_DEPART -> v.go ? 0 : -1;
            };
            if (used < 0) return; // 이 단계를 아직 못 끝냄
            left -= used;
            v.step++;
            v.elapsed = 0;
            v.route = null;
            v.meeting = null;
            v.go = false;
        }
    }

    /** 두 차량이 함께 하는 단계. 상대가 고장 나거나 멈춰 있으면 나아가지 않는다. */
    private double together(Vehicle v, Step s, double left) {
        Vehicle other = vehicles.get(s.with());
        if (other == null || other.faulted || other.held) return -1;
        double used = stay(v, CARGO_SEC, left);
        if (used >= 0 && s.type() == Step.Type.BOARD) v.ridingIn = other.agent.id();
        if (used >= 0 && s.type() == Step.Type.ALIGHT) v.ridingIn = null;
        return used;
    }

    /** 이 차량에 탄 로봇이 있는지 */
    private boolean rider(Vehicle v) {
        return vehicles.values().stream().anyMatch(o -> v.agent.id().equals(o.ridingIn));
    }

    /** 지금 단계의 접점에 나오는 사람 */
    private Person person(Vehicle v) {
        Person p = person(v.order.orderId().split("/")[0]);
        return switch (v.order.steps().get(v.step).type()) {
            case HANDOVER, WAIT_PASSENGERS -> p == Person.SENDER_ABSENT ? Person.NORMAL : p;
            case LET_OFF -> p == Person.ABSENT && v.meeting != null && v.meeting.key.startsWith("via-") ? p : Person.NORMAL; // 경유지에서 문을 열지 않음
            case LOAD -> p == Person.SENDER_ABSENT ? Person.ABSENT : Person.NORMAL;
            default -> Person.NORMAL;
        };
    }

    /** 사람이 코드를 넣고, 플랫폼의 명령으로 문을 열고, 사람이 옮긴 뒤 알리고, 플랫폼의 명령으로 문을 닫는다. */
    private double meet(Vehicle v, Step s, double left) {
        if (v.meeting == null) v.meeting = new Meeting(s.contact());
        Meeting m = v.meeting;
        v.elapsed += left;
        if (!m.authenticated && !m.closing) {
            m.authenticated = person(v) != Person.ABSENT && v.elapsed >= CODE_SEC;
        }
        if (!m.closing || v.elapsed < m.closeAt) return -1;
        // 이미 인계가 확정된 접점을 이어서 할 때는 닫기만 한다
        double end = m.openAt < 0 ? m.closeAt : Math.max(m.closeAt, switch (s.type()) {
            case WAIT_PASSENGERS -> boardingSec(s);
            case LET_OFF -> s.seconds();
            default -> CARGO_SEC;
        });
        return v.elapsed < end ? -1 : Math.clamp(left - (v.elapsed - end), 0, left);
    }

    private VehicleState.Contact contact(Vehicle v) {
        Meeting m = v.meeting;
        if (m == null || v.order == null) return null;
        boolean opened = m.openAt >= 0 && v.elapsed >= m.openAt, passenger = v.order.steps().get(v.step).type() == Step.Type.WAIT_PASSENGERS || v.order.steps().get(v.step).type() == Step.Type.LET_OFF;
        boolean declared = opened && v.elapsed >= m.openAt + (person(v) == Person.SLOW ? SLOW_SEC : HANDS_SEC);
        return new VehicleState.Contact(m.key, m.authenticated, m.wrong, opened && !(m.closing && v.elapsed >= m.closeAt), declared ? passenger ? "차량 버튼" : "로봇 버튼" : null,
                declared && (person(v) != Person.FORGETS || v.elapsed >= m.openAt + FORGOT_SEC), m.closing && v.elapsed >= m.closeAt);
    }

    /** 끝냈으면 쓴 시간, 아니면 -1 */
    private double move(Vehicle v, Step s, double left) {
        v.ridingIn = null; // 임무가 실패한 뒤 거점으로 보내는 로봇은 운영자가 PBV에서 꺼낸 것으로 본다
        if (v.route == null) {
            v.route = travel.route(v.agent, s.maxSpeedKph(), v.x, v.y, s.x(), s.y());
            v.leg = 1;
        }
        double used = 0;
        while (v.leg < v.route.x().length) {
            double tx = v.route.x()[v.leg], ty = v.route.y()[v.leg];
            double mps = travel.speedMps(v.route.kph()[v.leg - 1]);
            double d = Math.hypot(tx - v.x, ty - v.y);
            double go = Math.min(d, mps * (left - used));
            if (go > 0) {
                v.x += (tx - v.x) * go / d;
                v.y += (ty - v.y) * go / d;
                v.battery = Math.max(0, v.battery - go / 1000 * cfg.batteryPctPerKm());
                v.speedKph = mps * 3.6;
            }
            if (go < d) return -1;
            used += d / mps;
            v.leg++;
        }
        v.x = s.x();
        v.y = s.y();
        return used;
    }

    private static double stay(Vehicle v, double need, double left) {
        double used = Math.min(left, need - v.elapsed);
        v.elapsed += used;
        return v.elapsed >= need ? used : -1;
    }

    private VehicleState state(Vehicle v, Instant now) {
        VehicleState.Mode m = v.faulted ? VehicleState.Mode.FAULT : v.held ? VehicleState.Mode.HELD
                : v.order == null ? VehicleState.Mode.IDLE : v.speedKph > 0 ? VehicleState.Mode.MOVING : VehicleState.Mode.AT_STOP;
        return new VehicleState(v.agent.id(), v.x, v.y, v.speedKph, v.battery, m, v.faulted, v.lastOrderId, v.step, now, v.ridingIn, contact(v),
                v.code == null && v.diagnosis == null && v.restarted == null && !v.manual ? null : new VehicleState.Maintenance(v.code, v.diagnosis, v.restarted, v.manual, false), v.passengers,
                v.doorStuck ? "문이 닫히지 않음" : null, v.form);
    }
}
