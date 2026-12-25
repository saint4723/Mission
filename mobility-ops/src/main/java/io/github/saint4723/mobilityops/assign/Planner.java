package io.github.saint4723.mobilityops.assign;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

import org.slf4j.LoggerFactory;

import io.github.saint4723.mobilityops.mission.CallPlanner.StopPoint;
import io.github.saint4723.mobilityops.mission.Mission;

/**
 * 역할분담 문서에서 ETRI가 정하는 것 가운데 차량 할당({@link Allocator}) 말고 나머지: 접점 추천, 칸 배정, 환적 방식과 중계거점.
 * 다른 알고리즘은 이 인터페이스를 구현하고 설정 mobility.planner로 골라 바꿔 끼운다.
 * 할 수 있는 것은 플랫폼이 이미 걸러 후보로 주고, 답이 후보에 없으면 후보의 첫째를 쓴다.
 */
public interface Planner {
    /** 환적 방식과 중계거점을 정한 연계 배송 임무 하나와, 차량의 지금 상태로 어림한 전달 시각 */
    record Way(Mission mission, Instant arrive) {}

    /**
     * 추천할 승차점을 추천하는 순서로 고른다. 고객에게는 최대 {@link #POINTS}곳을 보여 준다.
     *
     * @param reachable 승객이 걸어갈 수 있고 차량이 설 수 있는 곳. 걷는 거리가 짧은 순서
     */
    List<StopPoint> stopPoints(List<StopPoint> reachable);

    /** @param free 이 화물이 들어가는 빈 칸. 작은 칸부터 */
    Mission.Cell cell(List<Mission.Cell> free);

    /** @param ways 할 수 있는 방법. 빨리 전달하는 순서 */
    Way way(List<Way> ways);

    int POINTS = 3;

    /** 답이 후보에 있는지 확인한다. 답하지 못했거나 후보에 없으면 첫째 후보로 이어 간다 */
    static <T> T ask(Supplier<T> answer, List<T> candidates) {
        try {
            T got = answer.get();
            if (candidates.contains(got)) return got;
            LoggerFactory.getLogger(Planner.class).warn("계획 알고리즘의 답이 후보에 없어 첫째 후보를 씁니다: {}", got);
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(Planner.class).warn("계획 알고리즘이 답하지 못해 첫째 후보를 씁니다", e);
        }
        return candidates.getFirst();
    }

    static List<StopPoint> askPoints(Planner planner, List<StopPoint> reachable) {
        if (reachable.isEmpty()) return reachable;
        List<StopPoint> got = List.of();
        try {
            got = planner.stopPoints(reachable).stream().filter(reachable::contains).distinct().limit(POINTS).toList();
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(Planner.class).warn("계획 알고리즘이 승차점을 추천하지 못해 가까운 순서로 추천합니다", e);
        }
        return got.isEmpty() ? reachable.stream().limit(POINTS).toList() : got;
    }
}
