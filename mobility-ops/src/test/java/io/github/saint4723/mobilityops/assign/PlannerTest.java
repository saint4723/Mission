package io.github.saint4723.mobilityops.assign;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.mission.CallPlanner.StopPoint;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;

/** 바꿔 끼운 계획 알고리즘이 잘못 답해도 플랫폼은 할 수 있는 것 가운데서 이어 간다. */
class PlannerTest {
    static final List<StopPoint> NEAR = List.of(stop(10), stop(20), stop(30), stop(40));

    static StopPoint stop(int walk) {
        return new StopPoint(new Point(walk, 0), "승차점 " + walk, walk);
    }

    static Planner points(List<StopPoint> answer) {
        return new QuickestPlanner() {
            @Override
            public List<StopPoint> stopPoints(List<StopPoint> reachable) {
                if (answer == null) throw new IllegalStateException("고장");
                return answer;
            }
        };
    }

    @Test
    void usesAnAnswerThatIsPossible() {
        assertEquals("b", Planner.ask(() -> "b", List.of("a", "b")));
        assertEquals(List.of(NEAR.get(3), NEAR.get(1)), Planner.askPoints(points(List.of(NEAR.get(3), stop(99), NEAR.get(1), NEAR.get(3))), NEAR));
    }

    @Test
    void fallsBackWhenTheAnswerIsNotPossible() {
        assertEquals("a", Planner.ask(() -> "c", List.of("a", "b")));
        assertEquals("a", Planner.ask(() -> null, List.of("a", "b")));
        assertEquals("a", Planner.ask(() -> { throw new IllegalStateException("고장"); }, List.of("a", "b")));
        for (List<StopPoint> bad : java.util.Arrays.asList(null, List.<StopPoint>of(), List.of(stop(99)))) assertEquals(NEAR.subList(0, 3), Planner.askPoints(points(bad), NEAR));
        assertEquals(List.of(), Planner.askPoints(points(null), List.of()));
    }
}
