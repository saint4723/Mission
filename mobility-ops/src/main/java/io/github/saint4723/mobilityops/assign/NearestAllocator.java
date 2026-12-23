package io.github.saint4723.mobilityops.assign;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 먼저 들어온 일부터 가장 빨리 닿는 빈 차량을 준다. 한번 정하면 바꾸지 않는다. 비교 기준으로 남겨 둔다. */
@Component
@ConditionalOnProperty(name = "mobility.allocator", havingValue = "nearest")
public class NearestAllocator implements Allocator {
    @Override
    public Map<String, String> assign(Instant now, List<Job> jobs) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        for (Job j : jobs) {
            j.options().stream().filter(o -> !used.contains(o.agent().id()))
                    .min(Comparator.comparingDouble((Option o) -> Math.rint(o.seconds())).thenComparing(o -> -Math.rint(o.state().batteryPct())).thenComparing(o -> o.agent().id()))
                    .ifPresent(o -> {
                        used.add(o.agent().id());
                        out.put(j.missionId(), o.agent().id());
                    });
        }
        return out;
    }

    @Override
    public boolean revises() {
        return false;
    }
}
