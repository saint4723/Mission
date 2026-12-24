package io.github.saint4723.mobilityops.fleet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;

/** 차량 현황: 등록 정보와 마지막 상태. 조건에 맞는 후보를 추린다. */
@Component
public class FleetRegistry implements VehicleLink.StateListener {
    /** 태스크가 차량에 요구하는 것 */
    public record Need(Collection<String> capabilities, String zone, Integer minBatteryPct, Integer minPassengerCapacity, Agent.Odd serviceOdd,
                       Parcel parcel) {}

    public record Parcel(Double weightKg, String size, String temperature) {}

    /** 후보와, 후보가 되지 못한 차량의 이유 */
    public record Candidates(List<Agent> agents, Map<String, String> rejected) {}

    private static final Map<String, String> TEMPERATURE = Map.of("ambient", "상온", "chilled", "냉장", "frozen", "냉동");

    private final Map<String, Agent> agents = new LinkedHashMap<>();
    private final Map<String, VehicleState> states = new LinkedHashMap<>();

    @Override
    public void onState(VehicleState s) {
        states.put(s.agentId(), s);
    }

    public void replaceAll(Collection<Agent> list) {
        agents.clear();
        list.forEach(a -> agents.put(a.id(), a));
        states.keySet().retainAll(agents.keySet());
    }

    public void clearStates() {
        states.clear();
    }

    public Collection<Agent> agents() {
        return agents.values();
    }

    public Agent agent(String id) {
        return agents.get(id);
    }

    public VehicleState state(String id) {
        return states.get(id);
    }

    public Collection<VehicleState> states() {
        return states.values();
    }

    public Candidates candidates(Collection<String> ids, Need need, Predicate<String> busy) {
        List<Agent> ok = new ArrayList<>();
        Map<String, String> no = new LinkedHashMap<>();
        for (String id : ids) {
            Agent a = agents.get(id);
            VehicleState s = states.get(id);
            String why = a == null ? "등록되지 않음" : s == null ? "연결 안 됨" : reject(a, s, need, busy);
            if (why == null) ok.add(a);
            else no.put(id, why);
        }
        return new Candidates(ok, no);
    }

    private static String reject(Agent a, VehicleState s, Need n, Predicate<String> busy) {
        if (s.faulted()) return "고장";
        if (busy.test(a.id())) return "다른 임무 수행 중";
        if (n.minBatteryPct() != null && s.batteryPct() < n.minBatteryPct()) return "배터리 " + Math.round(s.batteryPct()) + "%";
        return unfit(a, n);
    }

    /** 태스크와, 같은 차량이 이어서 할 태스크가 요구하는 것 */
    public static Need need(Mission m, Mission.Task t) {
        Set<String> caps = new LinkedHashSet<>(t.requires);
        Integer battery = t.minBatteryPct, seats = t.minPassengerCapacity;
        for (Mission.Task o : m.slot(t.slot)) {
            if (o == t || o.state.isFinal()) continue;
            caps.addAll(o.requires);
            if (o.minPassengerCapacity != null) seats = seats == null ? o.minPassengerCapacity : Integer.valueOf(Math.max(seats, o.minPassengerCapacity));
        }
        Parcel parcel = m.delivery == null || t.maxWeightKg == null && t.parcelSize == null ? null : new Parcel(t.maxWeightKg, t.parcelSize, m.delivery.temperature);
        return new Need(caps, t.zone, battery, seats, m.serviceOdd, parcel);
    }

    /** 지금 상태와 상관없이 이 차량이 할 수 없는 이유. 할 수 있으면 null */
    public static String unfit(Agent a, Need n) {
        if (!a.capabilities().containsAll(n.capabilities())) return "필요한 능력 없음";
        if (n.minPassengerCapacity() != null && a.passengerCapacity() < n.minPassengerCapacity()) return "정원 " + a.passengerCapacity() + "명";
        if (n.parcel() != null) {
            Agent.Cargo c = a.cargo();
            if (c == null) return "화물칸 없음";
            if (n.parcel().weightKg() != null && c.maxWeightKg() < n.parcel().weightKg()) return c.maxWeightKg() + "kg까지 적재";
            if (n.parcel().size() != null && !c.sizes().contains(n.parcel().size())) return "크기 " + n.parcel().size() + " 적재 불가";
            if (n.parcel().temperature() != null && !c.temperatures().contains(n.parcel().temperature())) return TEMPERATURE.get(n.parcel().temperature()) + " 화물 적재 불가";
        }
        if (n.zone() != null && (a.odd() == null || !a.odd().zones().contains(n.zone()))) return "구역 " + n.zone() + " 운행 불가";
        List<String> gaps = OddMatch.gaps(a, n.serviceOdd());
        return gaps.isEmpty() ? null : String.join(", ", gaps);
    }
}
