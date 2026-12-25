package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.road.RoadNetwork;

/** 저장소의 세종 길망을 넣고 돌린다. 다른 시험은 길망 없이 직선으로 다닌다. */
class RoadDayTest extends PlatformTest {
    static final Point SHOP = new Point(420, 260), DOOR = new Point(2300, 1500);
    /** 가게, 문 앞, 시험 서비스의 중계거점 둘 */
    static final List<Point> ENDS = List.of(SHOP, DOOR, new Point(500, 300), new Point(2200, 1400));
    @Autowired Travel travel;

    @BeforeEach
    void roads() throws Exception {
        copyRepo();
        Files.createDirectories(repo.resolve("road-network"));
        Files.copy(sejongRoads(), repo.resolve("road-network/sejong.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        platform.reset(TUESDAY.withHour(11));
        assertEquals(List.of(), platform.configErrors());
        assertNotNull(platform.config().roads());
    }

    String log() {
        return events.after(0).stream().map(e -> e.at() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    /** 움직이는 차량이 제 길 위에 있는지. 길에서 떨어진 가게, 문 앞, 거점, 차고지에 드나드는 구간은 뺀다 */
    double offRoadShare(int minutes) {
        int moving = 0, off = 0;
        for (int i = 0; i < minutes * 6; i++) {
            platform.advance(10);
            for (var a : fleet.agents()) {
                VehicleState s = fleet.state(a.id());
                if (s.mode() != VehicleState.Mode.MOVING) continue;
                moving++;
                boolean entrance = Stream.concat(ENDS.stream(), Stream.of(new Point(a.homeX(), a.homeY()))).anyMatch(p -> Math.hypot(p.x() - s.x(), p.y() - s.y()) < 110);
                if (entrance) continue;
                if (platform.config().roads().offRoad(Travel.mode(a), s.x(), s.y()) > 1) off++;
            }
        }
        assertTrue(moving > 100, moving + "번만 움직임");
        return (double) off / moving;
    }

    @ParameterizedTest
    @ValueSource(strings = {"staffManual", "lockerVia", "robotBoarding"})
    void relayArrivesWhenPromised(String method) {
        Mission m = find(platform.relay(new RelayPlanner.Request("relay-sejong-demo", SHOP, DOOR, 3.0, "S", null, "pin", 180, method, false)));
        platform.advance(5);
        var eta = engine.eta(m);
        double off = offRoadShare(100);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        long gap = m.delivery.finishedAt.getEpochSecond() - eta.getEpochSecond();
        assertTrue(Math.abs(gap) < 240, "예상 " + eta + ", 실제 " + m.delivery.finishedAt + "\n" + log());
        assertTrue(off < 0.01, "길 밖에서 움직인 비율 " + off);
    }

    static double metres(Point a, Point b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    String callService() {
        return platform.config().services().entrySet().stream().filter(e -> "drt".equals(e.getValue().get("serviceType"))).findFirst().orElseThrow().getKey();
    }

    /** 승객이 있는 곳에서 걸어갈 수 있는 차도 위의 자리를 가까운 순서로 추천하고, 고른 자리에서 태운다 */
    @Test
    void passengersWalkToAStopPoint() {
        String id = callService();
        var roads = platform.config().roads();
        Random r = new Random(7);
        int found = 0;
        Point from = null, to = null;
        for (int i = 0; i < 200; i++) {
            Point p = new Point(-500 + r.nextInt(3000), -300 + r.nextInt(2000));
            List<CallPlanner.StopPoint> near;
            try {
                near = CallPlanner.recommend(platform.config(), id, p);
            } catch (IllegalArgumentException outside) {
                continue;
            }
            assertTrue(near.size() <= 3);
            for (int k = 0; k < near.size(); k++) {
                var s = near.get(k);
                assertTrue(metres(s.at(), p) <= 300);
                if (s.name() == null) assertTrue(roads.offRoad(RoadNetwork.Mode.CAR, s.at().x(), s.at().y()) < 0.01);
                if (k > 0) assertTrue(s.walkM() >= near.get(k - 1).walkM());
                for (int j = 0; j < k; j++) if (s.name() == null || near.get(j).name() == null) assertTrue(metres(s.at(), near.get(j).at()) >= 79.9);
            }
            if (near.size() < 2 || near.get(1).name() != null) continue;
            found++;
            if (from == null) from = p;
            else if (to == null && metres(from, p) > 700) to = p;
        }
        assertTrue(found > 20, found + "곳");
        Point chosen = CallPlanner.recommend(platform.config(), id, from).get(1).at();
        Mission m = find(platform.call(new CallPlanner.Request(id, chosen, to, 1, null)));
        assertEquals(chosen.x(), m.call.pickupX, 0.01); // 승객이 고른 둘째 승차점을 그대로 쓴다
        Point nearest = CallPlanner.recommend(platform.config(), id, to).getFirst().at();
        assertEquals(nearest.x(), m.call.destX, 0.01); // 고르지 않았으면 가장 가까운 승차점
        assertTrue(m.call.dropoffMovedM > 0);
        platform.change(m.id, "destination", from, null, false);
        assertEquals(CallPlanner.recommend(platform.config(), id, from).getFirst().at().x(), m.call.destX, 0.01);
        platform.advance(3600);
        assertEquals(Result.DELIVERED, m.call.result, log());
    }

    @Test
    void callsAndRoutesFollowTheRoads() {
        platform.reset(TUESDAY.withHour(6));
        for (int i = 0; i < 32; i++) {
            try {
                platform.randomCall(platform.config().services().entrySet().stream().filter(e -> "drt".equals(e.getValue().get("serviceType"))).findFirst().orElseThrow().getKey());
            } catch (IllegalArgumentException busy) {
                // 최대 대기 안에 갈 차가 없으면 받지 않는다
            }
            platform.advance(900);
        }
        platform.advance(3600 * 3);
        assertTrue(engine.missions().stream().filter(m -> m.startAt.isBefore(platform.now().minusSeconds(7200))).allMatch(m -> m.state.isFinal()), log());
        assertTrue(engine.missions().stream().filter(m -> m.call != null).anyMatch(m -> m.call.result == Result.DELIVERED), log());
        assertTrue(engine.missions().stream().filter(m -> m.call != null && m.call.result == Result.DELIVERED && !m.call.riskNotified)
                .allMatch(m -> m.call.boardedAt.getEpochSecond() - m.call.deadline.getEpochSecond() < 240), log());
    }

    /** 서비스 에디터가 필요한 차량 수를 셀 때와 한 회차의 시간이 같은지. 값은 scenario-editor/web/test/crew.test.mjs와 맞춘다 */
    @Test
    void aTripTakesAsLongAsTheEditorSays() {
        platform.reset(TUESDAY.withHour(6));
        Mission m = engine.missions().stream().filter(x -> "pbv-weekday-commute".equals(x.serviceId)).findFirst().orElseThrow();
        List<Step> trip = m.tasks.stream().flatMap(t -> t.steps.stream()).filter(s -> s.trip() != null && s.trip() == 0 && s.type() != Step.Type.WAIT_UNTIL && s.type() != Step.Type.WAIT_DEPART).toList();
        Agent a = platform.config().agents().get("PBV-01");
        for (var want : Map.of(30.0, 2448L, 40.0, 2029L, 50.0, 1763L).entrySet()) {
            Agent v = new Agent(a.id(), a.type(), a.name(), a.capabilities(), a.passengerCapacity(), a.home(), a.homeX(), a.homeY(),
                    new Agent.Odd(a.odd().zones(), a.odd().timeOfDay(), a.odd().weather(), want.getKey()), a.cargo());
            assertEquals(want.getValue(), travel.finish(Instant.EPOCH, trip.getFirst().x(), trip.getFirst().y(), trip, 0, trip.size(), v).getEpochSecond(), want.getKey() + "km/h");
        }
    }

    @Test
    void anUnreadableNetworkIsAConfigError() throws Exception {
        Files.writeString(repo.resolve("road-network/sejong.json"), "{\"edges\": [");
        platform.reset(TUESDAY.withHour(11));
        assertTrue(platform.configErrors().stream().anyMatch(e -> e.startsWith("road-network")), platform.configErrors().toString());
    }

    @Test
    void withoutTheFileItGoesStraightAndSaysSo() throws Exception {
        Files.delete(repo.resolve("road-network/sejong.json"));
        platform.reset(TUESDAY.withHour(11));
        assertTrue(platform.config().notices().stream().anyMatch(n -> n.contains("직선 거리")));
        assertEquals(Math.hypot(1000, 1000), travel.route(RoadNetwork.Mode.CAR, 50, 0, 0, 1000, 1000).metres(), 1e-6);
    }

    @Test
    void theFileMayBeUnderTheYamlFolder() throws Exception {
        Path root = repo.resolve("road-network/sejong.json"), yaml = repo.resolve("YAML/road-network/sejong.json");
        Files.createDirectories(yaml.getParent());
        Files.move(root, yaml);
        try {
            platform.reset(TUESDAY.withHour(11));
            assertNotNull(platform.config().roads());
            assertTrue(platform.config().notices().stream().noneMatch(n -> n.contains("길망")), platform.config().notices().toString());
            Files.writeString(root, "{\"edges\": ["); // 둘 다 있으면 YAML/ 쪽만 읽는다
            platform.reset(TUESDAY.withHour(11));
            assertEquals(List.of(), platform.configErrors());
            assertNotNull(platform.config().roads());
        } finally {
            Files.deleteIfExists(yaml);
        }
    }

    /** 다른 시험이 같은 임시 저장소를 쓰지 않도록 치운다 */
    @AfterAll
    static void clean() throws Exception {
        Files.deleteIfExists(repo.resolve("road-network/sejong.json"));
    }
}
