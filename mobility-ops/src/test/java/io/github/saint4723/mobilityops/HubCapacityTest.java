package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.RelayPlanner.Request;

/** 중계거점의 환적 자리(capacity). PBV 5대와 배송로봇 12대로 거점이 붐비게 만들어, 정한 수보다 많이 서지 않고 서로 기다리다 멈추지도 않는지 본다. */
class HubCapacityTest extends PlatformTest {
    static final Point SHOP = new Point(420, 260), DOOR = new Point(2300, 1500);
    static final String WEST = "RH-WEST", EAST = "RH-EAST", THIRD = "RH-WEST2";
    final Map<String, Point> hubs = new HashMap<>(Map.of(WEST, new Point(500, 300), EAST, new Point(2200, 1400)));
    final Map<String, Integer> limit = new HashMap<>();
    final Map<String, Integer> most = new HashMap<>();

    /** @param third 서쪽 거점 가까이에 자리가 하나인 거점을 더 둔다 */
    void start(int west, int east, boolean third) throws Exception {
        copyRepo();
        Path fleetFile = repo.resolve("YAML/fleet/relay-demo-fleet.yaml");
        String text = Files.readString(fleetFile);
        String[] agents = text.substring(text.indexOf("  - id: PBV-11")).split("(?=  - id: )");
        StringBuilder more = new StringBuilder(text);
        List<String> ids = new ArrayList<>(List.of("PBV-11", "PBV-12", "DR-11", "DR-12", "DR-13", "DR-14"));
        for (int i = 3; i <= 5; i++) more.append(copy(agents[0], "PBV-1" + i, ids));
        for (int i = 15; i <= 18; i++) more.append(copy(agents[2], "DR-" + i, ids));
        for (int i = 19; i <= 22; i++) more.append(copy(agents[4], "DR-" + i, ids));
        Files.writeString(fleetFile, more);
        replace("YAML/assignments/relay-demo-2027-03.yaml", "PBV-11, PBV-12, DR-11, DR-12, DR-13, DR-14", String.join(", ", ids));
        Path hubFile = repo.resolve("relay-hubs/relay-demo.yaml");
        String[] hub = Files.readString(hubFile).split("(?=  - id: )");
        String out = hub[0] + hub[1].replace("capacity: 2", "capacity: " + west) + hub[2].replace("capacity: 2", "capacity: " + east);
        if (third) {
            out = out.stripTrailing() + "\n" + hub[1].replace("RH-WEST", THIRD).replace("서쪽 중계거점", "서쪽 둘째 중계거점").replace("x: 500, y: 300", "x: 560, y: 200").replace("capacity: 2", "capacity: 1");
            replace("YAML/services/relay-sejong-demo.yaml", "relayHubs: [RH-WEST, RH-EAST]", "relayHubs: [RH-WEST, RH-EAST, " + THIRD + "]");
            hubs.put(THIRD, new Point(560, 200));
            limit.put(THIRD, 1);
        }
        Files.writeString(hubFile, out);
        limit.put(WEST, west);
        limit.put(EAST, east);
        platform.reset(TUESDAY.withHour(11));
        assertEquals(List.of(), platform.configErrors());
    }

    static String copy(String agent, String id, List<String> ids) {
        ids.add(id);
        return agent.replaceFirst("id: [A-Z0-9-]+", "id: " + id).replaceFirst("name: .*", "name: " + id).stripTrailing() + "\n";
    }

    static void replace(String file, String from, String to) throws Exception {
        Path f = repo.resolve(file);
        String s = Files.readString(f);
        assertTrue(s.contains(from), file);
        Files.writeString(f, s.replace(from, to));
    }

    /** 10초마다 거점에 서 있는 PBV를 센다. 환적은 1분 넘게 걸리므로 놓치지 않는다 */
    void run(int seconds) {
        for (int i = 0; i < seconds; i += 10) {
            platform.advance(Math.min(10, seconds - i));
            hubs.forEach((id, at) -> {
                List<String> here = fleet.agents().stream().filter(a -> a.id().startsWith("PBV-1"))
                        .filter(a -> Math.hypot(fleet.state(a.id()).x() - at.x(), fleet.state(a.id()).y() - at.y()) < 0.5).map(a -> a.id()).toList();
                most.merge(id, here.size(), Math::max);
                assertTrue(here.size() <= limit.get(id), platform.now() + " " + id + "에 " + here + "\n" + log());
            });
        }
    }

    Mission order(Point from, Point to, String method, int deadlineMin) {
        String id = platform.relay(new Request("relay-sejong-demo", from, to, 3.0, "S", null, "pin", deadlineMin, method, false));
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    String log() {
        return events.after(0).stream().map(e -> e.at() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    static List<String> route(Mission m) {
        return m.relay.hubs.stream().map(h -> h.id()).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"staffManual", "lockerVia", "robotBoarding", "direct"})
    void neverMoreThanTheCapacity(String method) throws Exception {
        start(1, 1, false);
        List<Mission> all = List.of(order(SHOP, DOOR, method, 300), order(SHOP, DOOR, method, 300), order(SHOP, DOOR, method, 300));
        run(3600 * 3);
        assertTrue(all.stream().allMatch(m -> m.delivery.result == Result.DELIVERED), log());
        assertTrue(happened("hubFull"), log());
        assertTrue(most.values().stream().anyMatch(n -> n == 1));
    }

    @Test
    void usesEverySpaceItHas() throws Exception {
        start(3, 3, false);
        for (int i = 0; i < 3; i++) order(SHOP, DOOR, "robotBoarding", 300);
        run(3600);
        assertEquals(3, most.get(WEST), log());
        assertFalse(happened("hubFull"), log());
    }

    /** 동쪽으로 가는 차와 서쪽으로 가는 차가 서로 상대가 서 있는 자리를 기다리면 영영 멈춘다 */
    @Test
    void oppositeDirectionsDoNotBlockEachOther() throws Exception {
        start(1, 1, false);
        List<Mission> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) all.add(i % 2 == 0 ? order(SHOP, DOOR, "staffManual", 400) : order(DOOR, SHOP, "staffManual", 400));
        run(3600 * 5);
        assertTrue(all.stream().allMatch(m -> m.delivery.result == Result.DELIVERED), log());
    }

    @Test
    void picksAnotherHubWhenTheNearestIsFull() throws Exception {
        start(1, 3, true);
        Mission first = order(SHOP, DOOR, "staffManual", 200);
        run(1);
        Mission second = order(SHOP, DOOR, "staffManual", 200);
        assertNotEquals(route(first).getFirst(), route(second).getFirst(), log());
        run(3600 * 2);
        assertEquals(Result.DELIVERED, first.delivery.result, log());
        assertEquals(Result.DELIVERED, second.delivery.result, log());
        assertFalse(happened("hubFull"), log());
    }

    /** 기다릴 시간까지 넣어 어림하므로 접수할 때 알려 준 도착 시각이 크게 어긋나지 않는다 */
    @Test
    void theEstimateCountsTheWait() throws Exception {
        start(1, 1, false);
        for (int i = 0; i < 2; i++) {
            order(SHOP, DOOR, "staffManual", 300);
            run(5);
        }
        Mission last = order(SHOP, DOOR, "staffManual", 300);
        run(5);
        var eta = engine.eta(last);
        run(3600 * 3);
        assertEquals(Result.DELIVERED, last.delivery.result, log());
        long off = last.delivery.finishedAt.getEpochSecond() - eta.getEpochSecond();
        assertTrue(Math.abs(off) < 300, "예상 " + eta + ", 실제 " + last.delivery.finishedAt + "\n" + log());
    }

    /** 고장 난 PBV는 맡은 일이 없어져도 자리를 막고 있고, 고쳐서 떠나면 다음 차가 들어온다 */
    @Test
    void aBrokenPbvKeepsItsSpace() throws Exception {
        start(1, 1, false);
        Mission first = order(SHOP, DOOR, "staffManual", 300);
        while (first.task("trunk-load-1").state != TaskState.RUNNING) run(1);
        String pbv = first.task("trunk-load-1").agentId;
        platform.fault(pbv, true);
        Mission second = order(SHOP, DOOR, "staffManual", 300);
        run(3600);
        assertEquals(TaskState.WAITING, second.task("trunk-approach-1").state, log());
        platform.fault(pbv, false);
        run(3600 * 2);
        assertEquals(Result.DELIVERED, second.delivery.result, log());
    }

    /** 요청과 고장이 뒤섞여도 정한 수를 지키고, 모두 고치면 남은 임무가 끝난다 */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void busyDayWithFaults(int seed) throws Exception {
        Random r = new Random(seed);
        start(1 + r.nextInt(2), 1, seed % 2 == 0);
        String[] methods = {"staffManual", "lockerVia", "robotBoarding", "direct", null};
        List<String> broken = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            boolean east = r.nextBoolean();
            try {
                order(east ? SHOP : DOOR, east ? DOOR : SHOP, methods[r.nextInt(methods.length)], 120 + r.nextInt(300));
            } catch (IllegalArgumentException full) {
                assertTrue(full.getMessage().contains("보관함") || full.getMessage().contains("차량") || full.getMessage().contains("거점"), full.getMessage());
            }
            run(60 + r.nextInt(400));
            if (r.nextInt(3) == 0) {
                String id = "PBV-1" + (1 + r.nextInt(5));
                platform.fault(id, true);
                broken.add(id);
            }
            if (r.nextInt(3) == 0 && !broken.isEmpty()) platform.fault(broken.removeFirst(), false);
        }
        broken.forEach(id -> platform.fault(id, false));
        run(3600 * 7);
        assertTrue(engine.missions().stream().filter(m -> m.relay != null).allMatch(m -> m.state.isFinal()), log());
        assertTrue(engine.missions().stream().filter(m -> m.relay != null).filter(m -> m.delivery.result == Result.DELIVERED).count() >= 5, log());
    }
}
