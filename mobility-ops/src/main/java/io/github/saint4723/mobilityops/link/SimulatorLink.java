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

/** 가상 차량. 주문의 단계를 차례로 수행하며 상태를 보고한다. 시간은 advance로만 간다. */
@Component
public class SimulatorLink implements VehicleLink {
    static final int DOOR_SEC = 5;
    /** 화물을 싣거나 수령인이 인증하고 꺼내는 시간 */
    static final int CARGO_SEC = 60;

    private static final class Vehicle {
        Agent agent;
        double x, y, battery = 100, speedKph;
        Order order;
        String lastOrderId;
        int step;
        double elapsed; // 지금 단계에서 지난 시간(초)
        boolean held, faulted;
        VehicleState.Outcome outcome;
    }

    private final Map<String, Vehicle> vehicles = new LinkedHashMap<>();
    private final Set<String> noRecipient = new HashSet<>();
    private final PlatformProperties.Sim cfg;

    public SimulatorLink(PlatformProperties props) {
        this.cfg = props.sim();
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
            }
            vehicles.put(a.id(), v);
        }
        v.agent = a;
    }

    public void clear() {
        vehicles.clear();
        noRecipient.clear();
    }

    /** 이 임무의 수령인은 나타나지 않는다 */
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
                case LOAD, UNLOAD -> stay(v, CARGO_SEC, left);
                case HANDOVER -> handover(v, s, left);
                case WAIT_UNTIL -> s.until().isAfter(now) ? -1 : 0;
            };
            if (used < 0) return; // 이 단계를 아직 못 끝냄
            left -= used;
            v.step++;
            v.elapsed = 0;
        }
    }

    private double handover(Vehicle v, Step s, double left) {
        if (!noRecipient.contains(v.order.orderId().split("/")[0])) return stay(v, CARGO_SEC, left);
        double used = stay(v, s.seconds(), left);
        if (used >= 0) v.outcome = VehicleState.Outcome.NO_RECIPIENT;
        return used;
    }

    /** 끝냈으면 쓴 시간, 아니면 -1 */
    private double move(Vehicle v, Step s, double left) {
        double mps = Travel.speedMps(v.agent.maxSpeedKph(), s.maxSpeedKph(), cfg.cruiseFactor());
        double d = Math.hypot(s.x() - v.x, s.y() - v.y);
        double go = Math.min(d, mps * left);
        if (go > 0) {
            v.x += (s.x() - v.x) * go / d;
            v.y += (s.y() - v.y) * go / d;
            v.battery = Math.max(0, v.battery - go / 1000 * cfg.batteryPctPerKm());
            v.speedKph = mps * 3.6;
        }
        if (go < d) return -1;
        v.x = s.x();
        v.y = s.y();
        return d / mps;
    }

    private static double stay(Vehicle v, double need, double left) {
        double used = Math.min(left, need - v.elapsed);
        v.elapsed += used;
        return v.elapsed >= need ? used : -1;
    }

    private static VehicleState state(Vehicle v, Instant now) {
        VehicleState.Mode m = v.faulted ? VehicleState.Mode.FAULT : v.held ? VehicleState.Mode.HELD
                : v.order == null ? VehicleState.Mode.IDLE : v.speedKph > 0 ? VehicleState.Mode.MOVING : VehicleState.Mode.AT_STOP;
        return new VehicleState(v.agent.id(), v.x, v.y, v.speedKph, v.battery, m, v.faulted, v.lastOrderId, v.step, v.outcome, now);
    }
}
