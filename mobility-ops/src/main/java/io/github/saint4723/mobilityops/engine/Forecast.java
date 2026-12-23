package io.github.saint4723.mobilityops.engine;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;

/** 여러 차량이 함께 하는 임무에서 태스크마다 끝날 시각을 어림한다. 앞 태스크, 만나야 하는 상대, 현장요원의 근무 시간을 따진다. */
final class Forecast {
    private static final class Car {
        final Agent agent;
        Instant free;
        double x, y;

        Car(Agent agent, VehicleState at, Instant now) {
            this.agent = agent;
            this.free = now;
            this.x = at.x();
            this.y = at.y();
        }
    }

    private Forecast() {}

    /** 태스크 id마다 끝날 시각. 끝난 태스크는 now로 둔다. team은 차량 자리마다 맡을 차량이다 */
    static Map<String, Instant> ends(Mission m, Map<Integer, Agent> team, Map<Integer, VehicleState> states, Instant now, double cruise) {
        Map<Integer, Car> cars = new HashMap<>();
        team.forEach((slot, a) -> cars.put(slot, new Car(a, states.get(slot), now)));
        Map<String, Instant> end = new HashMap<>();
        Map<String, Instant> ready = new HashMap<>();
        for (Task t : m.tasks) if (t.state.isFinal()) end.put(t.id, now);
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
                Instant start = t.syncWith.stream().map(ready::get).reduce(ready.get(t.id), Forecast::later);
                List<Step> left = t.steps.subList(t.progress, t.steps.size()).stream().map(s -> s.home() ? s.at(car.agent.homeX(), car.agent.homeY()) : s).toList();
                car.free = Travel.finish(start, car.x, car.y, left, 0, left.size(), car.agent.maxSpeedKph(), cruise);
                for (Step s : left) {
                    if (s.type() != Step.Type.MOVE && s.type() != Step.Type.ALIGHT) continue;
                    car.x = s.x();
                    car.y = s.y();
                }
                end.put(t.id, car.free);
                more = true;
            }
        }
        return end;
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
