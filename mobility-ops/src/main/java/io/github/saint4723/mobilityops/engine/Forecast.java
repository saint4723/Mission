package io.github.saint4723.mobilityops.engine;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntFunction;

import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;

/** 여러 차량이 함께 하는 임무에서 태스크마다 끝날 시각을 어림한다. 앞 태스크, 만나야 하는 상대, 현장요원의 근무 시간, 중계거점의 환적 자리를 따진다. */
final class Forecast {
    private static final class Car {
        final Agent agent;
        Instant free;
        double x, y;
        String bay; // 차지하고 있는 거점
        Instant since;
        boolean held; // 어림하는 동안이 아니라 실제로 지금 차지하고 있음

        Car(Agent agent, VehicleState at, Instant now) {
            this.agent = agent;
            this.free = now;
            this.x = at.x();
            this.y = at.y();
        }
    }

    /** @param ends 태스크 id마다 끝날 시각. 끝난 태스크는 now로 둔다
     *  @param visits 이 임무의 차량이 환적 자리를 차지할 시간 */
    record Result(Map<String, Instant> ends, List<Bays.Visit> visits) {}

    private Forecast() {}

    /**
     * @param team     차량 자리마다 맡을 차량
     * @param holding  차량 자리마다 지금 차지하고 있는 거점
     * @param taken    다른 임무의 차량이 환적 자리를 차지할 시간
     * @param capacity 거점의 환적 자리 수
     * @param rides    노선 운행편이 하는 태스크마다 끝날 시각
     * @param margin   만날 상대보다 얼마나 일찍 도착하게 떠나는지
     */
    static Result of(Mission m, Map<Integer, Agent> team, Map<Integer, VehicleState> states, Map<Integer, String> holding, List<Bays.Visit> taken, ToIntFunction<String> capacity,
                     Map<String, Instant> rides, Duration margin, Instant now, Travel travel) {
        List<Bays.Visit> visits = new ArrayList<>();
        Map<Integer, Car> cars = new HashMap<>();
        team.forEach((slot, a) -> cars.put(slot, new Car(a, states.get(slot), now)));
        holding.forEach((slot, hub) -> {
            Car car = cars.get(slot);
            if (car == null) return;
            car.bay = hub;
            car.since = now;
            car.held = true;
        });
        Map<String, Instant> end = new HashMap<>();
        Map<String, Instant> ready = new HashMap<>();
        for (Task t : m.tasks) if (t.state.isFinal()) end.put(t.id, now);
        rides.forEach((id, at) -> {
            ready.put(id, later(at, now));
            end.putIfAbsent(id, later(at, now));
        });
        for (boolean more = true; more;) {
            more = false;
            for (Task t : m.tasks) {
                Car car = cars.get(t.slot);
                if (end.containsKey(t.id) || car == null) continue;
                if (!ready.containsKey(t.id) && m.tasks.stream().takeWhile(o -> o != t).filter(o -> o.slot == t.slot).allMatch(o -> end.containsKey(o.id)) && end.keySet().containsAll(t.after)) {
                    Instant r = t.after.stream().map(end::get).reduce(car.free, Forecast::later);
                    ready.put(t.id, t.state == TaskState.WAITING ? onDuty(t.staffHours, r) : r);
                }
                if (!ready.containsKey(t.id) || !ready.keySet().containsAll(t.syncWith)) continue;
                Task meet = t.state == TaskState.WAITING && t.arriveWith != null ? m.task(t.arriveWith) : null;
                if (meet != null && !end.containsKey(meet.id) && cars.containsKey(meet.slot)) continue; // 상대가 도착할 때를 알아야 떠날 때를 안다
                Instant start = t.syncWith.stream().map(ready::get).reduce(ready.get(t.id), Forecast::later);
                List<Step> left = t.steps.subList(t.progress, t.steps.size()).stream().map(s -> s.home() ? s.at(car.agent.homeX(), car.agent.homeY()) : s).toList();
                if (meet != null && end.containsKey(meet.id)) {
                    Duration trip = Duration.between(start, travel.finish(start, car.x, car.y, left, 0, left.size(), car.agent));
                    start = later(start, end.get(meet.id).minus(margin).minus(trip));
                }
                if (!Objects.equals(t.bay, car.bay)) {
                    if (t.bay != null) start = Bays.free(taken, t.bay, capacity.applyAsInt(t.bay), start);
                    if (car.bay != null) visits.add(new Bays.Visit(car.bay, car.since, start, car.held));
                    car.bay = t.bay;
                    car.since = start;
                    car.held = false;
                }
                car.free = travel.finish(start, car.x, car.y, left, 0, left.size(), car.agent);
                for (Step s : left) {
                    if (s.type() != Step.Type.MOVE && s.type() != Step.Type.ALIGHT) continue;
                    car.x = s.x();
                    car.y = s.y();
                }
                end.put(t.id, car.free);
                more = true;
            }
        }
        for (Car car : cars.values()) if (car.bay != null) visits.add(new Bays.Visit(car.bay, car.since, car.free, car.held));
        return new Result(end, visits);
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    /** at부터 현장요원이 있는 가장 이른 시각. 근무 시간이 없으면 at 그대로 */
    static Instant onDuty(List<String> hours, Instant at) {
        if (hours.isEmpty() || ConfigSnapshot.within(hours, at)) return at;
        ZonedDateTime local = at.atZone(RouteMissionPlanner.KST);
        Instant best = null;
        for (String h : hours) {
            ZonedDateTime open = local.toLocalDate().atTime(LocalTime.parse(h.split("-")[0])).atZone(RouteMissionPlanner.KST);
            if (open.isBefore(local)) open = open.plus(Duration.ofDays(1));
            if (best == null || open.toInstant().isBefore(best)) best = open.toInstant();
        }
        return best;
    }
}
