package io.github.saint4723.mobilityops.engine;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;

/**
 * 중계거점의 환적 자리(정차면, relay-hubs의 capacity). PBV 한 대가 거점으로 떠날 때 한 자리를 잡고, 거점을 떠날 때 비운다.
 */
final class Bays {
    /** @param rest  다음에 갈 거점들
     *  @param stuck 고장 나서 스스로 비울 수 없음 */
    record Hold(String agentId, String hub, List<String> rest, boolean stuck) {}

    /** 한 자리를 차지할 것으로 보는 시간. held는 지금 차지하고 있음 */
    record Visit(String hub, Instant from, Instant to, boolean held) {}

    private Bays() {}

    /**
     * want를 들여도 되는지. 빈 자리가 있어도, 들였을 때 서로 상대의 자리를 기다리며 멈추게 되면 들이지 않는다.
     *
     * @param holds 지금 잡혀 있는 자리. want의 차량이 떠나려는 거점의 자리도 들어 있다
     */
    static boolean allows(Collection<Hold> holds, Hold want, ToIntFunction<String> capacity) {
        if (count(holds, want.hub()) >= capacity.applyAsInt(want.hub())) return false;
        Set<Hold> before = finishing(holds, capacity);
        Set<Hold> after = new HashSet<>(holds);
        after.removeIf(h -> h.agentId().equals(want.agentId()));
        after.add(want);
        Set<Hold> can = finishing(after, capacity);
        return can.contains(want) && before.stream().allMatch(h -> h.agentId().equals(want.agentId()) || can.contains(h));
    }

    private static long count(Collection<Hold> holds, String hub) {
        return holds.stream().filter(h -> h.hub().equals(hub)).count();
    }

    /** 차례를 잘 잡으면 남은 거점을 모두 거쳐 자리를 비울 수 있는 차량 */
    private static Set<Hold> finishing(Collection<Hold> holds, ToIntFunction<String> capacity) {
        Map<String, Long> used = new HashMap<>();
        for (Hold h : holds) used.merge(h.hub(), 1L, Long::sum);
        Set<Hold> done = new HashSet<>();
        for (boolean more = true; more;) {
            more = false;
            for (Hold h : holds) {
                if (h.stuck() || done.contains(h) || !h.rest().stream().allMatch(r -> used.getOrDefault(r, 0L) < capacity.applyAsInt(r))) continue;
                done.add(h);
                used.merge(h.hub(), -1L, Long::sum);
                more = true;
            }
        }
        return done;
    }

    /** at부터 이 거점에 빈 자리가 있는 가장 이른 시각 */
    static Instant free(List<Visit> visits, String hub, int capacity, Instant at) {
        List<Visit> here = visits.stream().filter(v -> v.hub().equals(hub) && v.to().isAfter(at)).sorted(Comparator.comparing(Visit::to)).toList();
        Instant t = at;
        for (int i = 0; ; i++) {
            Instant now = t;
            if (here.stream().filter(v -> !v.from().isAfter(now) && v.to().isAfter(now)).count() < capacity || i == here.size()) return t;
            t = here.get(i).to();
        }
    }
}
