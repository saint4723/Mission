package io.github.saint4723.mobilityops.assign;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.mission.CallPlanner.StopPoint;
import io.github.saint4723.mobilityops.mission.Mission;

/** 가장 가까운 승차점, 들어가는 가장 작은 칸, 가장 빨리 전달하는 방법을 고른다. */
@Component
@ConditionalOnProperty(name = "mobility.planner", havingValue = "quickest", matchIfMissing = true)
public class QuickestPlanner implements Planner {
    @Override
    public List<StopPoint> stopPoints(List<StopPoint> reachable) {
        return reachable.stream().limit(POINTS).toList();
    }

    @Override
    public Mission.Cell cell(List<Mission.Cell> free) {
        return free.getFirst();
    }

    @Override
    public Way way(List<Way> ways) {
        return ways.getFirst();
    }
}
