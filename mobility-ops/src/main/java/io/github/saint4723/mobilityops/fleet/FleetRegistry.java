package io.github.saint4723.mobilityops.fleet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;

/** 차량 현황: 등록 정보와 마지막 상태. 조건에 맞는 후보를 추린다. */
@Component
public class FleetRegistry implements VehicleLink.StateListener {
    /** 태스크가 차량에 요구하는 것 */
    public record Need(Collection<String> capabilities, String zone, Integer minBatteryPct, Integer minPassengerCapacity, Agent.Odd serviceOdd) {}

    /** 후보와, 후보가 되지 못한 차량의 이유 */
    public record Candidates(List<Agent> agents, Map<String, String> rejected) {}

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
            String why = a == null || s == null ? "등록되지 않음" : reject(a, s, need, busy);
            if (why == null) ok.add(a);
            else no.put(id, why);
        }
        return new Candidates(ok, no);
    }

    private static String reject(Agent a, VehicleState s, Need n, Predicate<String> busy) {
        if (s.faulted()) return "고장";
        if (busy.test(a.id())) return "다른 임무 수행 중";
        if (!a.capabilities().containsAll(n.capabilities())) return "필요한 능력 없음";
        if (n.minPassengerCapacity() != null && a.passengerCapacity() < n.minPassengerCapacity()) return "정원 " + a.passengerCapacity() + "명";
        if (n.minBatteryPct() != null && s.batteryPct() < n.minBatteryPct()) return "배터리 " + Math.round(s.batteryPct()) + "%";
        if (n.zone() != null && (a.odd() == null || !a.odd().zones().contains(n.zone()))) return "구역 " + n.zone() + " 운행 불가";
        List<String> gaps = OddMatch.gaps(a, n.serviceOdd());
        return gaps.isEmpty() ? null : String.join(", ", gaps);
    }
}
