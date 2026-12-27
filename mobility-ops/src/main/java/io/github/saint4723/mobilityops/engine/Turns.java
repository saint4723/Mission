package io.github.saint4723.mobilityops.engine;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Delivery;

/** 차량을 기다리는 배송의 차례. 우선순위가 높은 것부터, 같으면 먼저 들어온 것부터다. 호출은 탑승 시각을 약속하고 노선은 시각표대로 다니므로 차례를 바꾸지 않는다. */
public final class Turns {
    /** 이만큼 기다릴 때마다 한 등급 올린다. 낮은 요청이 뒤로 밀리기만 하지 않게 한다 */
    static final Duration AGING = Duration.ofMinutes(5);
    /** 오래 기다려도 여기까지만 올린다. 가장 높은 1은 운영자나 서비스가 정한 것뿐이다 */
    static final int AGED_MAX = 2;

    private Turns() {}

    /** 기다린 시간까지 따진 지금의 등급. 1이 가장 높다 */
    public static int level(Mission m, Instant now) {
        if (m.delivery == null) return Delivery.NORMAL;
        int p = m.delivery.priority;
        Instant since = since(m);
        if (p <= AGED_MAX || since == null || !waits(m)) return p;
        return (int) Math.max(AGED_MAX, p - Math.max(0, Duration.between(since, now).dividedBy(AGING)));
    }

    /** 차량을 찾기 시작한 때. 가맹점 주문은 조리가 끝날 때에 맞춰, 보관함에 맡기는 배송은 물품을 넣은 뒤에 찾는다 */
    private static Instant since(Mission m) {
        Delivery d = m.delivery;
        return d.order != null ? d.order.callAt : d.from != null ? d.callAt : d.requestedAt;
    }

    /** 아직 차량을 다 정하지 못한 배송인지 */
    public static boolean waits(Mission m) {
        return m.delivery != null && !m.held && !m.state.isFinal()
                && (m.tasks.stream().anyMatch(t -> !t.ride && !t.state.isFinal() && t.agentId == null) || m.rules.stream().anyMatch(r -> r.reassignUntil != null));
    }

    /** 처리할 차례. 기다리는 배송끼리만 자리를 바꾸고 나머지 임무는 들어온 순서 그대로 둔다 */
    static List<Mission> order(Collection<Mission> missions, Instant now) {
        List<Mission> out = new ArrayList<>(missions);
        // 등급이 같으면 들어온 순서를 지키는 정렬이다
        var sorted = out.stream().filter(Turns::waits).sorted(Comparator.comparingInt(m -> level(m, now))).iterator();
        out.replaceAll(m -> waits(m) ? sorted.next() : m);
        return out;
    }
}
