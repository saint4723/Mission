package io.github.saint4723.mobilityops.engine;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;

/**
 * 화물 PBV 한 대에 여러 배송을 함께 싣는 일. 배송마다 구획을 하나씩 주고, 어느 배송의 곳에 먼저 들를지 정한다.
 * 임무는 배송마다 따로이고, 차량에는 한 번에 한 배송의 주문만 보낸다. 차례가 아닌 배송의 태스크는 WAITING으로 기다린다.
 */
final class Loads {
    /** 구획이 더 많아도 들를 순서를 모두 따져 볼 수 있을 만큼만 싣는다 */
    private static final int MAX = 4;
    /** 기한을 넘기는 1초는 이만큼 늦게 끝나는 것과 같이 본다 */
    private static final double LATE = 1000;

    /** 한 곳에 가서 하는 일. steps의 처음은 이동이거나, 이미 그곳에 있으면 그곳에서 하는 일이다 */
    private record Visit(List<Step> steps) {}

    /** @param next 다음에 들를 배송, done: 배송마다 마칠 것으로 보는 시각 */
    private record Plan(Mission next, Map<String, Instant> done, double late) {}

    private final Collection<Mission> missions;
    private final FleetRegistry fleet;
    private final Travel travel;
    private final Map<String, Plan> plans = new HashMap<>(); // 이번 처리에서 이미 따진 차량
    private Instant now = Instant.EPOCH;

    Loads(Collection<Mission> missions, FleetRegistry fleet, Travel travel) {
        this.missions = missions;
        this.fleet = fleet;
        this.travel = travel;
    }

    void clock(Instant t) {
        now = t;
        plans.clear();
    }

    void changed(String agentId) {
        plans.remove(agentId);
    }

    /** 이 차량이 맡은 배송. 화물 PBV의 배송이 아니면 비어 있다 */
    List<Mission> on(String agentId) {
        return agentId == null ? List.of() : missions.stream().filter(m -> !m.state.isFinal() && m.delivery != null && m.delivery.pbv && m.tasks.stream().anyMatch(t -> agentId.equals(t.agentId) && !t.state.isFinal())).toList();
    }

    boolean shared(String agentId) {
        return on(agentId).size() > 1;
    }

    /** 지금 차량에 주문을 보내 둔 태스크. 차례를 기다리면 null */
    static Task active(Mission m) {
        return m.tasks.stream().filter(t -> t.agentId != null && (t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED)).findFirst().orElse(null);
    }

    /** m 말고 지금 이 차량을 움직이는 배송이 있는지 */
    boolean driven(String agentId, Mission m) {
        return on(agentId).stream().anyMatch(o -> o != m && active(o) != null);
    }

    /** m에 줄 구획의 번호 (1부터) */
    int compartment(String agentId, Mission m) {
        List<Integer> used = on(agentId).stream().filter(o -> o != m).map(o -> o.delivery.compartment).filter(Objects::nonNull).toList();
        int n = 1;
        while (used.contains(n)) n++;
        return n;
    }

    /** 차량의 다음 주문을 t로 해도 되는지. 하던 일과, 이미 닿은 곳의 인계가 먼저다 */
    boolean turn(Mission m, Task t) {
        List<Mission> all = on(t.agentId);
        if (all.size() < 2) return true;
        if (all.stream().anyMatch(o -> active(o) != null)) return false;
        if (t.steps.get(t.progress).type() != Step.Type.MOVE) return true;
        if (all.stream().anyMatch(o -> o != m && atSite(o, t.agentId))) return false;
        return plan(t.agentId, null).next == m;
    }

    private static boolean atSite(Mission m, String agentId) {
        return m.tasks.stream().filter(t -> agentId.equals(t.agentId) && t.state == TaskState.WAITING && t.after.stream().allMatch(a -> m.task(a).state == TaskState.COMPLETED))
                .anyMatch(t -> t.progress < t.steps.size() && t.steps.get(t.progress).type() != Step.Type.MOVE);
    }

    /** 가던 곳을 바꾸는 것이 나으면, 지금 가고 있는 배송. 인계하는 중이면 바꾸지 않는다 */
    Mission detour(String agentId) {
        changed(agentId);
        List<Mission> all = on(agentId);
        Mission driver = all.stream().filter(o -> active(o) != null).findFirst().orElse(null);
        if (all.size() < 2 || driver == null) return null;
        Task t = active(driver);
        if (t.progress >= t.steps.size() || t.steps.get(t.progress).type() != Step.Type.MOVE) return null;
        Plan p = compute(agentId, all, null);
        return p == null || p.next == driver ? null : driver;
    }

    /** m의 전달을 마칠 시각. 모르면 null */
    Instant eta(Mission m, String agentId) {
        Plan p = plan(agentId, m);
        return p == null ? null : p.done.get(m.id);
    }

    /** 이미 일하고 있는 이 차량에 m을 더 실을 수 있는지 */
    boolean fits(Mission m, String agentId) {
        Agent a = fleet.agent(agentId);
        VehicleState v = fleet.state(agentId);
        if (m.delivery == null || !m.delivery.pbv || a == null || a.cargo() == null || v == null || v.faulted()) return false;
        List<Mission> all = on(agentId);
        if (all.isEmpty() || all.contains(m) || all.size() >= Math.min(MAX, a.cargo().compartments())) return false;
        if (missions.stream().anyMatch(o -> !o.state.isFinal() && !all.contains(o) && o.tasks.stream().anyMatch(t -> agentId.equals(t.agentId) && !t.state.isFinal()))) return false;
        for (Mission o : all) if (o.held || !o.rules.isEmpty() || o.disposeFor != null || !o.serviceId.equals(m.serviceId) || !o.delivery.temperature.equals(m.delivery.temperature)) return false;
        return all.stream().mapToDouble(o -> o.delivery.weightKg).sum() + m.delivery.weightKg <= a.cargo().maxWeightKg();
    }

    /** m을 가장 빨리 전달할, 이미 일하고 있는 차량. 실려 있는 배송이 그 때문에 더 늦게 되거나 m이 기한을 넘기면 싣지 않는다 */
    Agent join(Mission m, List<Agent> agents) {
        Agent best = null;
        Instant soonest = null;
        for (Agent a : agents) {
            if (!fits(m, a.id())) continue;
            List<Mission> all = on(a.id()), with = new ArrayList<>(all);
            with.add(m);
            Mission driver = all.stream().filter(o -> active(o) != null).findFirst().orElse(null);
            if (driver != null) {
                Task t = active(driver);
                if (t.progress < t.steps.size() && t.steps.get(t.progress).type() == Step.Type.MOVE) driver = null; // 가는 중이면 순서를 바꿀 수 있다
            }
            Plan before = compute(a.id(), all, driver), after = compute(a.id(), with, driver);
            if (before == null || after == null || after.late > before.late + 1) continue;
            Instant at = after.done.get(m.id);
            if (at == null || soonest != null && !at.isBefore(soonest)) continue;
            best = a;
            soonest = at;
        }
        return best;
    }

    private Plan plan(String agentId, Mission extra) {
        return plans.computeIfAbsent(agentId, id -> {
            List<Mission> all = on(id);
            return compute(id, all.isEmpty() && extra != null ? List.of(extra) : all, all.stream().filter(o -> active(o) != null).findFirst().orElse(null));
        });
    }

    /** @param first 먼저 끝내야 하는 배송의 일. 없으면 null */
    private Plan compute(String agentId, List<Mission> all, Mission first) {
        VehicleState v = fleet.state(agentId);
        Agent a = fleet.agent(agentId);
        if (v == null || a == null) return null;
        // 운영자가 보류한 배송은 건너뛴다. 모두 보류했으면 차량도 서 있다
        List<Mission> go = all.stream().filter(m -> !m.held || m == first).toList();
        List<List<Visit>> visits = go.stream().map(Loads::visits).toList();
        if (visits.stream().allMatch(List::isEmpty)) return null;
        Search s = new Search(a, v, go, visits);
        s.go(-1, -1, v.x(), v.y(), 0, 0, first == null ? -1 : go.indexOf(first));
        Map<String, Instant> done = new LinkedHashMap<>();
        double late = 0;
        for (int i = 0; i < go.size(); i++) {
            if (visits.get(i).isEmpty()) continue;
            done.put(go.get(i).id, now.plus(Duration.ofSeconds(Math.round(s.bestDone[i]))));
            late += s.late(i, s.bestDone[i]);
        }
        return new Plan(s.bestFirst < 0 ? null : go.get(s.bestFirst), done, late);
    }

    /** 남은 일을 들를 곳마다 나눈다. 거점으로 돌아가는 길은 세지 않는다 */
    private static List<Visit> visits(Mission m) {
        List<Visit> out = new ArrayList<>();
        for (Task t : m.tasks) {
            if (t.state.isFinal()) continue;
            for (Step s : t.steps.subList(Math.min(t.progress, t.steps.size()), t.steps.size())) {
                if (s.home() && m.delivery.back == null && !m.delivery.returning) continue;
                if (s.type() == Step.Type.MOVE || out.isEmpty()) out.add(new Visit(new ArrayList<>()));
                out.getLast().steps.add(s);
            }
        }
        return out;
    }

    /** 배송마다 순서는 지키면서 들를 순서를 모두 따져, 늦는 시간의 합과 마치는 시각의 합이 가장 작은 것을 찾는다. */
    private final class Search {
        final Agent agent;
        final VehicleState from;
        final List<Mission> all;
        final List<List<Visit>> visits;
        final int[] at;
        final double[] done, bestDone;
        final Map<Long, Double> legs = new HashMap<>();
        double best = Double.MAX_VALUE;
        int bestFirst = -1;

        Search(Agent agent, VehicleState from, List<Mission> all, List<List<Visit>> visits) {
            this.agent = agent;
            this.from = from;
            this.all = all;
            this.visits = visits;
            at = new int[all.size()];
            done = new double[all.size()];
            bestDone = new double[all.size()];
        }

        double late(int i, double at) {
            Mission m = all.get(i);
            return m.delivery.returning || m.delivery.deadline == null ? 0 : Math.max(0, at - Duration.between(now, m.delivery.deadline).toSeconds());
        }

        void go(int first, int last, double x, double y, double time, double cost, int forced) {
            if (cost >= best) return;
            boolean end = true;
            for (int i = 0; i < all.size(); i++) {
                List<Visit> own = visits.get(i);
                if (at[i] >= own.size()) continue;
                end = false;
                if (forced >= 0 && i != forced && at[forced] < visits.get(forced).size()) continue;
                List<Step> steps = own.get(at[i]).steps;
                double[] to = {x, y};
                steps.stream().filter(s -> s.type() == Step.Type.MOVE).forEach(s -> {
                    to[0] = s.x();
                    to[1] = s.y();
                });
                int here = i * 16 + at[i];
                double leg = legs.computeIfAbsent((last + 1) * 1000L + here, k -> Duration.between(now, travel.finish(now, x, y, steps, 0, steps.size(), agent)).toMillis() / 1000.0);
                double t = time + leg, add = 0;
                at[i]++;
                if (at[i] == own.size()) {
                    done[i] = t;
                    add = t + LATE * late(i, t);
                }
                go(first < 0 ? i : first, here, to[0], to[1], t, cost + add, -1);
                at[i]--;
            }
            if (!end) return;
            best = cost;
            bestFirst = first;
            System.arraycopy(done, 0, bestDone, 0, done.length);
        }
    }
}
