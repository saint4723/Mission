package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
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
        Files.copy(Path.of(System.getProperty("mission.repo"), "road-network", "sejong.json"), repo.resolve("road-network/sejong.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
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
    @ValueSource(strings = {"staffManual", "lockerVia", "robotBoarding", "direct"})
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

    /** 다른 시험이 같은 임시 저장소를 쓰지 않도록 치운다 */
    @AfterAll
    static void clean() throws Exception {
        Files.deleteIfExists(repo.resolve("road-network/sejong.json"));
    }
}
