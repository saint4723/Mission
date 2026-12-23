package io.github.saint4723.mobilityops.assign;

import java.util.List;
import java.util.Optional;

import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.VehicleState;

/** 차량 할당. 조건을 만족하는 후보 가운데 한 대를 고른다. ETRI 알고리즘은 이 인터페이스를 구현해 바꿔 끼운다. */
public interface Allocator {
    record Candidate(Agent agent, VehicleState state) {}

    /** x, y는 태스크를 시작할 위치. 알맞은 차량이 없으면 빈 값. */
    record Request(String missionId, String taskId, double x, double y) {}

    Optional<Agent> choose(Request request, List<Candidate> candidates);
}
