package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.engine.Turns;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Delivery;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.store.PlatformStore;

/** 로봇이 모자랄 때 기다리는 배송의 차례 */
class PriorityTest extends PlatformTest {
    static final String ROBOT = "robot-naseong";
    @Autowired PlatformStore store;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    Mission deliver() {
        return find(platform.order(new DeliveryPlanner.Request(ROBOT, null, new Point(300, 200), new Point(500, 300), 1.0, "S", "ambient", "pin", 600, false)));
    }

    /** 한 대뿐인 로봇이 일하는 중에 n건이 기다린다. 두 대이면 같은 때에 비어 차례를 가릴 수 없다 */
    List<Mission> waiting(int n) {
        platform.fault("DR-02", true);
        platform.advance(1);
        deliver();
        platform.advance(2);
        List<Mission> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(deliver());
        platform.advance(2);
        for (Mission m : out) assertTrue(Turns.waits(m));
        return out;
    }

    /** 차량을 받은 순서 */
    List<Mission> served(List<Mission> all) {
        List<Mission> out = new ArrayList<>();
        for (int i = 0; i < 20000 && out.size() < all.size(); i++) {
            platform.advance(1);
            for (Mission m : all) if (m.tasks.getFirst().agentId != null && !out.contains(m)) out.add(m);
        }
        return out;
    }

    @Test
    void equalRequestsAreServedInOrderOfArrival() {
        List<Mission> w = waiting(4);
        assertEquals(w, served(w));
    }

    @Test
    void urgentGoesFirstAndLowGoesLast() {
        List<Mission> w = waiting(4);
        platform.prioritize(w.get(0).id, Delivery.LOW);
        platform.prioritize(w.get(3).id, Delivery.URGENT);
        assertEquals(List.of(w.get(3), w.get(1), w.get(2), w.get(0)), served(w));
        assertTrue(happened("priorityChanged"));
        platform.advance(7200);
        for (Mission m : w) assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void aRobotThatLeftIsNotTakenAway() {
        Mission a = deliver(), b = deliver();
        platform.advance(2);
        String first = a.tasks.getFirst().agentId, second = b.tasks.getFirst().agentId;
        Mission c = deliver();
        platform.prioritize(c.id, Delivery.URGENT);
        platform.advance(5);
        assertNull(c.tasks.getFirst().agentId);
        assertEquals(first, a.tasks.getFirst().agentId);
        assertEquals(second, b.tasks.getFirst().agentId);
    }

    @Test
    void waitingRaisesTheLevelButNeverToUrgent() {
        Mission m = waiting(1).getFirst();
        Instant from = m.delivery.requestedAt;
        m.delivery.priority = Delivery.LOW;
        assertEquals(9, Turns.level(m, from.plusSeconds(299)));
        assertEquals(8, Turns.level(m, from.plusSeconds(300)));
        assertEquals(5, Turns.level(m, from.plusSeconds(1200)));
        assertEquals(2, Turns.level(m, from.plusSeconds(36000)));
        m.delivery.priority = Delivery.URGENT;
        assertEquals(1, Turns.level(m, from.plusSeconds(36000)));
    }

    /** 늦게 온 보통 요청이 이어져도 낮은 요청이 끝내 차례를 받는다 */
    @Test
    void aLowRequestIsNotPushedBackForever() {
        List<Mission> w = waiting(1);
        Mission low = w.getFirst();
        platform.prioritize(low.id, Delivery.LOW);
        List<Mission> normal = new ArrayList<>();
        int passed = 0;
        while (low.tasks.getFirst().agentId == null && passed < 100) {
            long queue = engine.missions().stream().filter(Turns::waits).count();
            if (queue < 4) normal.add(deliver());
            platform.advance(60);
            passed++;
        }
        double usual = normal.stream().filter(m -> m.tasks.getFirst().startedAt != null).mapToLong(m -> Duration.between(m.delivery.requestedAt, m.tasks.getFirst().startedAt).toMinutes()).average().orElseThrow();
        System.out.println("BENCH 보통 요청이 늘 3건 넘게 기다릴 때: 낮은 요청 " + passed + "분, 보통 요청 평균 " + Math.round(usual) + "분 기다림");
        assertTrue(passed > usual && passed < 100, passed + "분");
    }

    @Test
    void theServiceSetsTheDefaultAndRestartKeepsIt() throws Exception {
        Path f = repo.resolve("YAML/services/robot-naseong.yaml");
        Files.writeString(f, Files.readString(f).replaceFirst("(?m)^robotDelivery:", "robotDelivery:\n  priority: 3"));
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
        Mission m = waiting(1).getFirst();
        assertEquals(3, m.delivery.priority);
        platform.prioritize(m.id, Delivery.URGENT);
        String saved = db.queryForObject("select data -> 'delivery' ->> 'priority' from mission where id = ?", String.class, m.id);
        assertEquals("1", saved);
    }

    @Test
    void anOutOfRangeDefaultIsRefused() throws Exception {
        Path f = repo.resolve("YAML/services/robot-naseong.yaml");
        Files.writeString(f, Files.readString(f).replaceFirst("(?m)^robotDelivery:", "robotDelivery:\n  priority: 0"));
        platform.reset(TUESDAY.withHour(13));
        assertNotEquals(List.of(), platform.configErrors());
    }

    @Test
    void onlyDeliveriesHaveAPriority() {
        String call = platform.call(new CallPlanner.Request("drt-sejong-north", new Point(500, 500), new Point(1500, 900), 1, null));
        assertThrows(IllegalArgumentException.class, () -> platform.prioritize(call, 1));
        String id = deliver().id;
        assertThrows(IllegalArgumentException.class, () -> platform.prioritize(id, 0));
        assertThrows(IllegalArgumentException.class, () -> platform.prioritize(id, 10));
    }

    /** 이 값을 적기 전에 저장한 배송은 보통으로 읽는다 */
    @Test
    void anOldMissionReadsAsNormal() {
        Mission m = waiting(1).getFirst();
        db.update("update mission set data = data #- '{delivery,priority}' where id = ?", m.id);
        Mission old = store.missions(m.run, m.startAt.minusSeconds(3600)).stream().filter(x -> x.id.equals(m.id)).findFirst().orElseThrow();
        assertEquals(Delivery.NORMAL, old.delivery.priority);
    }
}
