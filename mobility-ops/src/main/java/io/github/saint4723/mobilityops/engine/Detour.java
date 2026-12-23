package io.github.saint4723.mobilityops.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;

/** 하던 연계 배송의 중계거점을 바꾼다. 이미 끝낸 일은 두고, 바뀐 거점에서 할 일과 그곳으로 가는 일만 새로 한다. */
final class Detour {
    private Detour() {}

    /**
     * 거점을 바꾼 임무. m은 그대로 둔다. 바뀌는 거점에서 화물을 옮기기 시작했으면 바꿀 수 없으므로 null
     *
     * @param base 지금 거점으로 다시 펼친 m
     * @param alt  다른 거점으로 펼친 m
     */
    static Mission graft(Mission m, Mission base, Mission alt) {
        List<Task> tasks = new ArrayList<>();
        for (Task t : m.tasks) {
            Task was = base.task(t.id), next = alt.task(t.id);
            if (was == null || next == null || !Objects.equals(was.zone, next.zone)) return null;
            if (Objects.equals(was.hub, next.hub)) {
                tasks.add(t);
                continue;
            }
            if (t.state != TaskState.WAITING && !moveOnly(t)) return null;
            next.agentId = t.agentId;
            next.orderSeq = t.orderSeq; // 주문 번호가 겹치지 않게
            tasks.add(next);
        }
        alt.tasks = tasks;
        alt.relay.holder = m.relay.holder;
        alt.relay.heldAt = m.relay.heldAt;
        alt.relay.ridingIn = m.relay.ridingIn;
        return alt;
    }

    /** 이동만 하는 일은 하는 중이거나 마쳤어도 다른 곳으로 다시 갈 수 있다 */
    private static boolean moveOnly(Task t) {
        return t.state != TaskState.FAILED && t.steps.stream().allMatch(s -> s.type() == Step.Type.MOVE);
    }
}
