package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Request;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;

/** 예시 배송로봇 서비스(robot-naseong)에 요청을 넣어 전달, 반송, 고장, 대기, 거절을 확인한다. 거점에서 수령지까지 약 11분 걸린다. */
class DeliveryTest extends PlatformTest {
    static final Point DOOR = new Point(640, 410);

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(11));
        assertEquals(List.of(), platform.configErrors());
    }

    static Request parcel(double kg, String temperature, int deadlineMin, boolean noRecipient) {
        return new Request("robot-naseong", "base-naseong", null, DOOR, kg, "S", temperature, "pin", deadlineMin, noRecipient);
    }

    Mission order(Request r) {
        String id = platform.order(r);
        return find(id);
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    static String robot(Mission m) {
        return m.tasks.getFirst().agentId;
    }

    void home(String agent) {
        var s = fleet.state(agent);
        assertEquals(100, s.x(), 1);
        assertEquals(60, s.y(), 1);
        assertFalse(engine.busy(agent));
    }

    @Test
    void deliversAndReturnsToBase() {
        Mission m = order(parcel(2, null, 60, false));
        assertEquals(State.PLANNED, m.state);
        until("11:05");
        assertEquals(State.RUNNING, m.state);
        assertTrue(m.delivery.loaded);
        var eta = engine.eta(m);
        until("11:20");
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertTrue(Math.abs(eta.getEpochSecond() - m.delivery.finishedAt.getEpochSecond()) < 20, "예상 " + eta + ", 실제 " + m.delivery.finishedAt);
        assertEquals(State.COMPLETED, m.state); // 거점으로 돌아가는 일은 임무에 들지 않는다
        assertTrue(happened("returnHome"));
        until("11:30");
        home(robot(m));
        assertFalse(happened("deadlineRisk"));
        assertTrue(events.openAlerts().isEmpty());
        assertEquals("COMPLETED", db.queryForObject("select state from mission where id = ?", String.class, m.id));
    }

    /** 돌아가는 길은 임무가 아니므로, 거점에 닿기 전에도 다음 배송을 받는다 */
    @Test
    void takesTheNextDeliveryOnTheWayHome() {
        platform.fault("DR-02", true);
        Mission first = order(parcel(2, null, 60, false));
        while (first.state != State.COMPLETED) platform.advance(1);
        platform.advance(30);
        assertEquals("DR-01", robot(first));
        assertTrue(Math.hypot(fleet.state("DR-01").x() - 100, fleet.state("DR-01").y() - 60) > 50);
        Mission next = order(parcel(2, null, 60, false));
        platform.advance(2);
        assertEquals("DR-01", robot(next));
        platform.advance(3600);
        assertEquals(Result.DELIVERED, next.delivery.result);
        home("DR-01");
    }

    @Test
    void returnsTheParcelWhenNobodyComes() {
        Mission m = order(parcel(2, null, 60, true));
        until("11:20");
        assertNull(m.delivery.result);
        assertFalse(m.delivery.noShow); // 10분을 기다린다
        until("11:24");
        assertTrue(m.delivery.noShow);
        // 반송하는 중에 서버가 꺼졌다 켜져도 이어 간다
        platform.close();
        engine.clear();
        platform.restartForTest();
        until("11:50");
        m = find(m.id);
        assertEquals(Result.RETURNED, m.delivery.result);
        assertFalse(m.delivery.loaded);
        assertEquals(State.COMPLETED, m.state);
        home(robot(m));
    }

    @Test
    void noShowSurvivesRestartBeforeArrival() {
        Mission m = order(parcel(2, null, 60, true));
        until("11:06");
        platform.close();
        engine.clear();
        platform.restartForTest();
        until("11:50");
        assertEquals(Result.RETURNED, find(m.id).delivery.result);
    }

    @Test
    void otherRobotTakesOverBeforeLoading() {
        // 픽업지가 거점에서 떨어져 있어 가는 데 5분쯤 걸린다
        Mission m = order(new Request("robot-naseong", null, new Point(400, 60), DOOR, 2.0, "S", null, "qr", 60, false));
        until("11:02");
        String broken = robot(m);
        platform.fault(broken, true);
        assertTrue(happened("reassigned"));
        assertNotEquals(broken, robot(m));
        until("12:00");
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertTrue(events.openAlerts().isEmpty());
        platform.fault(broken, false);
        until("12:10");
        home(broken);
    }

    @Test
    void operatorRecoversTheParcelWhenLoadedRobotBreaks() {
        Mission m = order(parcel(2, null, 60, false));
        until("11:05");
        platform.fault(robot(m), true);
        assertEquals(State.REPLANNING, m.state); // 어떻게 할지 정할 때까지 기다린다
        assertNull(m.delivery.result);
        assertFalse(happened("reassigned"));
        assertTrue(events.openAlerts().stream().anyMatch(a -> a.message().contains("회수")));
        field(robot(m), "collect", "taken");
        assertEquals(Result.RECOVERED, m.delivery.result);
        assertEquals(State.FAILED, m.state);
        platform.intervene(engine.incidents().open().getFirst().no, "done", "바퀴를 갈았음");
        until("11:20");
        home(robot(m));
        assertTrue(engine.incidents().open().isEmpty());
    }

    @Test
    void faultAtAnyMinuteEndsTheMission() {
        for (int min = 1; min < 25; min++) {
            platform.reset(TUESDAY.withHour(11));
            Mission m = order(parcel(2, null, 60, min % 2 == 0));
            until("11:%02d".formatted(min));
            String broken = robot(m);
            platform.fault(broken, true);
            until("12:20");
            if (m.disposeFor != null) field(broken, "collect", "taken", "done");
            until("12:30");
            assertTrue(m.state.isFinal(), min + "분에 고장: " + m.state);
            assertNotNull(m.delivery.result, min + "분에 고장");
            platform.fault(broken, false);
            until("13:00");
            home("DR-01");
            home("DR-02");
        }
    }

    @Test
    void ordersWaitTheirTurn() throws Exception {
        List<Mission> all = List.of(order(parcel(1, null, 90, false)), order(parcel(1, null, 90, false)), order(parcel(1, null, 90, false)), order(parcel(1, null, 90, false)));
        until("11:10");
        assertNotEquals(robot(all.get(0)), robot(all.get(1)));
        assertNull(robot(all.get(2)));
        assertFalse(happened("noCandidate")); // 바쁠 뿐이므로 알리지 않는다
        // 설정을 다시 읽어도 기다리던 요청은 남는다
        platform.reloadConfig();
        assertEquals(State.PLANNED, all.get(2).state);
        until("12:30");
        assertTrue(all.stream().allMatch(m -> m.delivery.result == Result.DELIVERED));
        assertFalse(all.get(3).delivery.finishedAt.isBefore(all.get(2).delivery.finishedAt));
    }

    @Test
    void warnsOnceWhenLate() {
        Mission m = order(parcel(2, null, 5, false));
        until("11:30");
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertEquals(1, events.after(0).stream().filter(e -> e.type().equals("deadlineRisk")).count());
        assertTrue(events.after(0).stream().anyMatch(e -> e.message().contains("고객 알림: 배송 1번 배송 지연 예상, 도착 예상 11:1")));
    }

    @Test
    void givesUpWhenNoRobotUntilDeadline() {
        platform.fault("DR-01", true);
        platform.fault("DR-02", true);
        Mission m = order(parcel(2, null, 30, false));
        until("11:01");
        assertTrue(happened("noCandidate"));
        until("11:32");
        assertEquals(State.FAILED, m.state);
        assertTrue(events.openAlerts().stream().anyMatch(a -> a.message().contains("고객 안내")));
    }

    @Test
    void cancelBringsTheParcelBack() {
        Mission m = order(parcel(2, null, 60, false));
        until("11:06");
        assertTrue(m.delivery.loaded);
        platform.cancel(m.id);
        until("11:20");
        assertEquals(State.CANCELLED, m.state);
        assertEquals(Result.RETURNED, m.delivery.result);
        home(robot(m));
    }

    @Test
    void chilledParcelGoesToTheRobotThatCanCarryIt() {
        assertEquals("DR-01", assigned(order(parcel(2, "chilled", 60, false))));
        assertNull(assigned(order(parcel(2, "chilled", 60, false)))); // DR-02는 비어 있어도 냉장을 못 싣는다
        assertEquals("DR-02", assigned(order(parcel(2, "ambient", 60, false))));
    }

    String assigned(Mission m) {
        platform.advance(2);
        return robot(m);
    }

    @Test
    void refusesWhatTheServiceCannotDo() throws Exception {
        refused(parcel(25, null, 60, false), "20kg까지");
        refused(parcel(2, "frozen", 60, false), "온도");
        refused(parcel(2, null, 0, false), "기한");
        refused(new Request("robot-naseong", "base-naseong", null, new Point(5000, 0), 2.0, "S", null, null, 60, false), "수령지가 서비스 구역 밖");
        refused(new Request("robot-naseong", "base-naseong", null, null, 2.0, "S", null, null, 60, false), "수령지를 골라");
        refused(new Request("robot-naseong", "nowhere", null, DOOR, 2.0, "S", null, null, 60, false), "픽업할 곳");
        refused(new Request("robot-naseong", "base-naseong", null, DOOR, 2.0, "L", null, null, 60, false), "크기");
        refused(new Request("pbv-weekday-commute", "base-naseong", null, DOOR, 2.0, "S", null, null, 60, false), "배송 서비스가 아닙니다");
        platform.reset(TUESDAY.withHour(9));
        refused(parcel(2, null, 60, false), "운영 시간이 아닙니다 (그날 10:00~20:00)");
        Path f = repo.resolve("YAML/fleet/sejong-fleet.yaml");
        Files.writeString(f, Files.readString(f).replace("temperatures: [ambient, chilled]", "temperatures: [ambient]"));
        platform.reset(TUESDAY.withHour(11));
        refused(parcel(2, "chilled", 60, false), "나를 수 있는 로봇이 없습니다");
        assertTrue(engine.missions().stream().allMatch(m -> m.delivery == null));
    }

    void refused(Request r, String why) {
        String msg = assertThrows(IllegalArgumentException.class, () -> platform.order(r)).getMessage();
        assertTrue(msg.contains(why), msg);
    }

    @Test
    void randomOrdersAreAccepted() {
        for (int i = 0; i < 30; i++) platform.randomOrder("robot-naseong");
        assertEquals(30, engine.missions().stream().filter(m -> m.delivery != null && m.warning == null).map(m -> m.id).distinct().count());
        until("14:30");
        assertTrue(engine.missions().stream().filter(m -> m.delivery != null).allMatch(m -> m.state.isFinal()));
    }
}
