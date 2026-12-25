package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.saint4723.mobilityops.mission.CallPlanner.Request;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;

/** 승객이 정한 보호자가 운행을 지켜보는 것 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GuardianTest extends PlatformTest {
    static final Point A = new Point(1000, 500), B = new Point(2400, 1700);
    @Value("${local.server.port}") int port;
    TestBrowser b;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        b = new TestBrowser("127.0.0.1", port);
    }

    Mission call(boolean guardian) {
        String id = platform.call(new Request("drt-sejong-north", A, B, 1, null), false, guardian);
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    void advanceUntil(BooleanSupplier done) {
        for (int i = 0; i < 3 * 3600 && !done.getAsBoolean(); i++) platform.advance(1);
        assertTrue(done.getAsBoolean());
    }

    static List<String> told(Mission m) {
        return m.call.guardianNotices.stream().map(Mission.Notice::text).toList();
    }

    static void inOrder(Mission m, String... parts) {
        List<String> all = told(m);
        assertEquals(parts.length, all.size(), all.toString());
        for (int i = 0; i < parts.length; i++) assertTrue(all.get(i).contains(parts[i]), all.toString());
    }

    @Test
    void followsTheRideWithoutCodes() {
        Mission m = call(true);
        String path = "/api/guardian/" + m.call.guardianToken;
        advanceUntil(() -> m.call.onboard);
        platform.advance(60);
        String seen = b.get(path).body();
        assertTrue(seen.contains("\"vehicleAt\":[36.") && seen.contains("\"riding\":true"), seen);
        m.contacts.values().forEach(c -> assertFalse(seen.contains(c.code)));
        assertFalse(seen.contains(m.call.token));
        advanceUntil(() -> m.state.isFinal());
        inOrder(m, "탑승 예정", "에 탐. 도착 예상", "하차 완료");
        String after = b.get(path).body();
        assertTrue(!after.contains("vehicleAt") && !after.contains("destination") && after.contains("\"done\":true"), after);
        assertEquals(404, b.get("/api/guardian/" + m.call.token).statusCode());
        assertEquals(404, b.get("/api/track/" + m.call.guardianToken).statusCode());
    }

    @Test
    void onlyWhenThePassengerChose() {
        Mission m = call(false);
        advanceUntil(() -> m.state.isFinal());
        assertNull(m.call.guardianToken);
        assertTrue(told(m).isEmpty());
        assertFalse(happened("guardianNotice"));
    }

    @Test
    void thePassengerStopsSharing() {
        Mission m = call(true);
        String key = m.call.guardianToken;
        assertEquals(200, b.get("/api/guardian/" + key).statusCode());
        assertEquals(200, b.post("/api/track/" + m.call.token + "/unshare", "{}", "X-Forwarded-Proto", "https").statusCode());
        assertEquals(404, b.get("/api/guardian/" + key).statusCode());
        advanceUntil(() -> m.state.isFinal());
        inOrder(m, "탑승 예정");
    }

    @Test
    void cancellingAndChangingAreTold() {
        Mission m = call(true);
        platform.advance(5);
        platform.change(m.id, "destination", new Point(2000, 1500), false);
        platform.cancelByCustomer(m.id);
        platform.advance(5);
        inOrder(m, "탑승 예정", "내릴 곳을 바꿈", "취소됨");
    }

    @Test
    void theShareMovesToTheReplacement() {
        Mission m = call(true);
        advanceUntil(() -> m.call.onboard);
        platform.advance(60);
        String broken = m.tasks.getFirst().agentId;
        platform.fault(broken, true);
        platform.advance(5);
        platform.chooseByPassenger(m.id, Mission.Choice.REASSIGN);
        platform.advance(30);
        String other = m.tasks.getFirst().agentId;
        assertNotEquals(broken, other);
        assertTrue(b.get("/api/guardian/" + m.call.guardianToken).body().contains("\"vehicle\":\"" + other + "\""));
        advanceUntil(() -> m.state.isFinal());
        inOrder(m, "탑승 예정", "에 탐", other + "가 대신 감", other + "로 갈아탐", "하차 완료");
    }

    @Test
    void alightingWhereItBrokeEndsTheShare() {
        Mission m = call(true);
        advanceUntil(() -> m.call.onboard);
        platform.advance(60);
        platform.fault(m.tasks.getFirst().agentId, true);
        platform.advance(5);
        platform.chooseByPassenger(m.id, Mission.Choice.ALIGHT);
        platform.advance(5);
        inOrder(m, "탑승 예정", "에 탐", "그 자리에서 내립니다", "하차 완료");
        assertTrue(b.get("/api/guardian/" + m.call.guardianToken).body().contains("\"done\":true"));
    }
}
