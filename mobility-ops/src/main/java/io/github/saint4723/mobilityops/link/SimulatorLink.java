package io.github.saint4723.mobilityops.link;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.road.RoadNetwork.Route;

/** 가상 차량. 주문의 단계를 차례로 수행하며 상태를 보고한다. 시간은 advance로만 간다. */
@Component
public class SimulatorLink implements VehicleLink {
    static final int DOOR_SEC = 5;
    /** 화물을 싣거나 옮기는 시간, 수령인이 인증하고 꺼내는 시간, 로봇이 PBV에 타거나 내리는 시간 */
    static final int CARGO_SEC = 60;
    /** 승객이 타는 데 걸리는 시간 */
    static final int BOARDING_SEC = 60;

    private static final class Vehicle {
        Agent agent;
        double x, y, battery = 100, speedKph;
        Order order;
        String lastOrderId;
        int step;
        double elapsed; // 지금 단계에서 지난 시간(초)
        boolean held, faulted;
        VehicleState.Outcome outcome;
        String ridingIn; // 타고 있는 PBV
        Route route; // 지금 단계에서 가는 길
        int leg; // 다음에 닿을 점
    }

    private final Map<String, Vehicle> vehicles = new LinkedHashMap<>();
    private final Set<String> noRecipient = new HashSet<>();
    private final Set<String> noPassenger = new HashSet<>();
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
            v.x = last == null ? a.homeX() : last.x();
            v.y = last == null ? a.homeY() : last.y();
            if (last != null) {
                v.battery = last.batteryPct();
                v.faulted = last.faulted();
                v.held = last.mode() == VehicleState.Mode.HELD;
                v.lastOrderId = last.orderId();
                v.step = last.stepIndex();
                v.outcome = last.outcome();
                v.ridingIn = last.ridingIn();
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

    public void clear() {
        vehicles.clear();
        noRecipient.clear();
        noPassenger.clear();
    }

    /** 이 임무의 수령인은 나타나지 않는다 */
    /** 이 호출의 승객은 나타나지 않는다 */
    public void noPassenger(String missionId) {
        noPassenger.add(missionId);
    }

    public void noRecipient(String missionId) {
        noRecipient.add(missionId);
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
        v.outcome = null;
    }

    @Override
    public void command(String agentId, Command c) {
        Vehicle v = vehicles.get(agentId);
        if (v == null) return;
        switch (c) {
            case HOLD -> v.held = true;
            case RESUME -> v.held = false;
            case CANCEL_ORDER -> {
                v.order = null;
                v.held = false;
            }
        }
    }

    public void fault(String agentId, boolean on) {
        Vehicle v = vehicles.get(agentId);
        if (v == null) throw new IllegalArgumentException("없는 차량: " + agentId);
        v.faulted = on;
        if (!on) v.held = false;
    }

    public void advance(double sec, Instant now, StateListener out) {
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
        if (v.faulted || v.held) return;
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
            double used = switch (s.type()) {
                case MOVE -> move(v, s, left);
                case DWELL -> stay(v, s.seconds(), left);
                case OPEN_DOOR, CLOSE_DOOR -> stay(v, DOOR_SEC, left);
                case LOAD, UNLOAD, DROP -> stay(v, CARGO_SEC, left);
                case GIVE, RECEIVE, BOARD, ALIGHT -> together(v, s, left);
                case WAIT_BOARDED -> rider(v) ? 0 : -1;
                case WAIT_ALIGHTED -> rider(v) ? -1 : 0;
                case HANDOVER -> handover(v, s, left);
                case WAIT_PASSENGERS -> passengers(v, s, left, now);
                case WAIT_UNTIL -> s.until().isAfter(now) ? -1 : 0;
            };
            if (used < 0) return; // 이 단계를 아직 못 끝냄
            left -= used;
            v.step++;
            v.elapsed = 0;
            v.route = null;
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

    private double handover(Vehicle v, Step s, double left) {
        if (!noRecipient.contains(v.order.orderId().split("/")[0])) return stay(v, CARGO_SEC, left);
        double used = stay(v, s.seconds(), left);
        if (used >= 0) v.outcome = VehicleState.Outcome.NO_RECIPIENT;
        return used;
    }

    private double passengers(Vehicle v, Step s, double left, Instant now) {
        if (!noPassenger.contains(v.order.orderId().split("/")[0])) return stay(v, BOARDING_SEC, left);
        double used = stay(v, s.seconds(), left);
        if (used < 0 || s.until() != null && now.isBefore(s.until().plusSeconds(s.seconds()))) return -1;
        v.outcome = VehicleState.Outcome.NO_PASSENGER;
        return used;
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

    private static VehicleState state(Vehicle v, Instant now) {
        VehicleState.Mode m = v.faulted ? VehicleState.Mode.FAULT : v.held ? VehicleState.Mode.HELD
                : v.order == null ? VehicleState.Mode.IDLE : v.speedKph > 0 ? VehicleState.Mode.MOVING : VehicleState.Mode.AT_STOP;
        return new VehicleState(v.agent.id(), v.x, v.y, v.speedKph, v.battery, m, v.faulted, v.lastOrderId, v.step, v.outcome, now, v.ridingIn);
    }
}
