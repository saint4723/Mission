package io.github.saint4723.mobilityops.assign;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Travel;

/** 시작 위치까지 길을 따라 가장 가까운 차량. 거리가 같으면 배터리가 많은 차량, 그다음은 id 순. */
@Component
public class NearestAllocator implements Allocator {
    private final Travel travel;

    public NearestAllocator(Travel travel) {
        this.travel = travel;
    }

    @Override
    public Optional<Agent> choose(Request r, List<Candidate> candidates) {
        return candidates.stream()
                .min(Comparator.comparingDouble((Candidate c) -> Math.rint(travel.metres(c.agent(), c.state().x(), c.state().y(), r.x(), r.y())))
                        .thenComparing(c -> -Math.rint(c.state().batteryPct()))
                        .thenComparing(c -> c.agent().id()))
                .map(Candidate::agent);
    }
}
