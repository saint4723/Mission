package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.RelayPlanner.Request;

/** 연계 배송(relay-sejong-demo): 서쪽에서 싣고 PBV로 건너 동쪽 수령지까지. 환적 방식 세 가지와 고장, 지연, 재시작을 확인한다. */
class RelayTest extends PlatformTest {
    static final Point SHOP = new Point(420, 260), DOOR = new Point(2300, 1500);

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(11));
        assertEquals(List.of(), platform.configErrors());
    }

    static Request parcel(String method) {
        return new Request("relay-sejong-demo", SHOP, DOOR, 3.0, "S", null, "pin", 90, method, false);
    }

    Mission order(Request r) {
        String id = platform.relay(r);
        return find(id);
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    static Set<String> team(Mission m) {
        return m.tasks.stream().map(t -> t.agentId).collect(Collectors.toCollection(TreeSet::new));
    }

    static String agent(Mission m, String task) {
        return m.task(task + "-1").agentId;
    }

    /** 임무가 어떻게 끝났든 차량은 모두 거점에 서 있고 아무 일도 맡고 있지 않아야 한다 */
    void allHome() {
        for (String id : List.of("PBV-11", "PBV-12", "DR-11", "DR-12", "DR-13", "DR-14")) {
            var s = fleet.state(id);
            var a = fleet.agent(id);
            assertFalse(engine.busy(id), id + "가 아직 일을 맡고 있음");
            assertNull(s.ridingIn(), id);
            assertEquals(0, Math.hypot(s.x() - a.homeX(), s.y() - a.homeY()), 1, id + "가 거점에 없음");
        }
    }

    String log() {
        return events.after(0).stream().map(e -> e.at() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"staffManual", "lockerVia", "robotBoarding"})
    void deliversByEveryMethod(String method) {
        Mission m = order(parcel(method));
        assertEquals(method, m.relay.method);
        var eta = engine.eta(m);
        until("12:20");
        assertEquals(State.COMPLETED, m.state, log());
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertNull(m.relay.holder);
        assertTrue(Math.abs(eta.getEpochSecond() - m.delivery.finishedAt.getEpochSecond()) < 180, "예상 " + eta + ", 실제 " + m.delivery.finishedAt);
        assertTrue(m.tasks.stream().allMatch(t -> t.state == TaskState.COMPLETED));
        assertEquals(method.equals("robotBoarding") ? 2 : 3, team(m).size());
        assertFalse(happened("deadlineRisk"), log());
        assertTrue(events.openAlerts().isEmpty(), log());
        until("12:40");
        allHome();
    }

    /** 예전 설정에 남은 직접 환적은 빼고 나머지 방식으로 나른다. 그것뿐이면 설정 오류로 알린다 */
    @Test
    void directTransferIsNoLongerUsed() throws Exception {
        methods("[staffManual, direct]");
        platform.reset(TUESDAY.withHour(11));
        assertEquals(List.of(), platform.configErrors());
        assertTrue(platform.config().notices().stream().anyMatch(n -> n.contains("직접 환적은 더 쓰지 않아")), platform.config().notices().toString());
        assertThrows(IllegalArgumentException.class, () -> order(parcel("direct")));
        assertEquals("staffManual", order(parcel(null)).relay.method);
        methods("[direct]");
        platform.reset(TUESDAY.withHour(11));
        assertTrue(platform.configErrors().toString().contains("쓸 수 있는 환적 방식이 없음"), platform.configErrors().toString());
    }

    static void methods(String list) throws Exception {
        java.nio.file.Path f = repo.resolve("YAML/services/relay-sejong-demo.yaml");
        java.nio.file.Files.writeString(f, java.nio.file.Files.readString(f).replaceFirst("transferMethods: .*", "transferMethods: " + list));
    }

    @Test
    void robotRidesInsideThePbv() {
        Mission m = order(parcel("robotBoarding"));
        while (m.relay.ridingIn == null) platform.advance(1);
        String robot = agent(m, "board"), pbv = agent(m, "trunk-haul");
        assertEquals(pbv, m.relay.ridingIn);
        platform.advance(60);
        var r = fleet.state(robot);
        var p = fleet.state(pbv);
        assertEquals(p.x(), r.x(), 0.01);
        assertTrue(r.x() > 510, "PBV와 함께 움직임");
        platform.close(); // 타고 가는 중에 서버가 꺼졌다 켜짐
        engine.clear();
        platform.restartForTest();
        until("12:20");
        assertEquals(Result.DELIVERED, find(m.id).delivery.result, log());
        until("12:40");
        allHome();
    }

    @Test
    void picksTheFastestMethodAndNearestHubs() {
        Mission m = order(parcel(null));
        Mission back = order(new Request("relay-sejong-demo", DOOR, SHOP, 3.0, "S", null, "pin", 120, "staffManual", false));
        assertEquals(List.of("동쪽 중계거점", "서쪽 중계거점"), back.relay.hubs.stream().map(h -> h.name()).toList());
        until("13:30");
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertEquals(Result.DELIVERED, back.delivery.result, log());
        long chosen = m.delivery.finishedAt.getEpochSecond() - m.startAt.getEpochSecond();
        for (String method : List.of("staffManual", "lockerVia", "robotBoarding")) {
            platform.reset(TUESDAY.withHour(11));
            Mission o = order(parcel(method));
            until("12:20");
            assertTrue(chosen <= o.delivery.finishedAt.getEpochSecond() - o.startAt.getEpochSecond() + 180, method);
        }
    }

    /** 어느 차량이 언제 고장 나도 임무가 끝나고, 화물이 사라지지 않으며, 고치면 모두 거점으로 돌아간다 */
    @ParameterizedTest
    @ValueSource(strings = {"staffManual", "lockerVia", "robotBoarding"})
    void faultAtAnyMinuteEndsTheMission(String method) {
        int cars = method.equals("robotBoarding") ? 2 : 3;
        for (int car = 0; car < cars; car++) {
            for (int min = 0; min < 42; min += 3) {
                platform.reset(TUESDAY.withHour(11));
                Mission m = order(parcel(method));
                platform.advance(60 * min + 20 + 7 * car);
                String broken = team(m).stream().toList().get(car);
                String where = method + " " + broken + " " + min + "분";
                platform.fault(broken, true);
                platform.advance(3600 * 2);
                if (m.disposeFor != null) field(broken, "collect", "taken", "done");
                platform.advance(60);
                assertTrue(m.state.isFinal(), where + ": " + m.state + "\n" + log());
                assertNotNull(m.delivery.result, where);
                if (m.delivery.result != Result.DELIVERED) assertFalse(events.openAlerts().isEmpty(), where + "\n" + log());
                platform.fault(broken, false);
                platform.advance(3600);
                allHome();
            }
        }
    }

    @Test
    void anotherPbvTakesOverBeforeLoading() {
        Mission m = order(parcel("staffManual"));
        platform.advance(30);
        String pbv = agent(m, "trunk-haul"), robot = agent(m, "first-pickup");
        platform.fault(pbv, true);
        platform.advance(2);
        assertTrue(happened("reassigned"));
        assertNotEquals(pbv, agent(m, "trunk-haul"));
        assertEquals(robot, agent(m, "first-pickup")); // 다른 차량은 하던 일을 그대로 한다
        until("12:20");
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    @Test
    void loadedPbvFaultLeavesTheParcelForTheOperator() {
        Mission m = order(parcel("staffManual"));
        while (m.task("trunk-haul-1").state != TaskState.RUNNING) platform.advance(1);
        String pbv = agent(m, "trunk-haul");
        assertEquals(pbv, m.relay.holder);
        platform.fault(pbv, true);
        assertEquals(State.REPLANNING, m.state, log());
        assertFalse(happened("reassigned"));
        assertTrue(events.openAlerts().stream().anyMatch(a -> a.message().contains("화물이 " + pbv + "에 실려")), log());
        assertThrows(IllegalArgumentException.class, () -> field(pbv, "transfer")); // 연계 배송은 옮겨 싣지 못한다
        platform.fault(pbv, false); // 현장요원의 조치 결과가 나올 때까지는 움직이지 않는다
        platform.advance(60);
        assertEquals(pbv, m.disposeFor);
        platform.intervene(engine.incidents().open().getFirst().no, "done", null);
        platform.advance(1800);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    @Test
    void faultOnTheWayBackDoesNotStopTheDelivery() {
        Mission m = order(parcel("staffManual"));
        while (m.task("trunk-unload-1").state != TaskState.COMPLETED) platform.advance(1);
        platform.advance(30);
        assertFalse(engine.busy(agent(m, "trunk-unload"))); // 화물을 내린 PBV는 임무가 끝나기 전에도 다음 일을 받을 수 있다
        platform.fault(agent(m, "trunk-unload"), true);
        until("12:20");
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        assertEquals(State.COMPLETED, m.state);
        assertTrue(events.after(0).stream().noneMatch(e -> e.message().startsWith("고객 알림") && (e.message().contains("고장") || e.message().contains("지연"))), log());
    }

    @Test
    void robotKeepsTheParcelAtItsBaseWhenNobodyComes() {
        Mission m = order(new Request("relay-sejong-demo", SHOP, DOOR, 3.0, "S", null, "pin", 90, "staffManual", true));
        until("12:30");
        assertEquals(Result.RETURNED, m.delivery.result, log());
        assertEquals(State.COMPLETED, m.state);
        assertTrue(events.after(0).stream().anyMatch(e -> e.message().contains("로봇 거점에 보관")), log());
        until("12:45");
        allHome();
    }

    @Test
    void lockerKeepsTheParcelUntilStaffArrive() throws Exception {
        staff("12:00-20:00");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> order(new Request("relay-sejong-demo", SHOP, DOOR, 30.0, "S", null, "pin", 90, null, false))).getMessage().contains("20kg"));
        Mission m = order(new Request("relay-sejong-demo", SHOP, DOOR, 3.0, "S", null, "pin", 120, "lockerVia", false));
        until("11:40");
        assertEquals("서쪽 무인보관함", m.relay.heldAt, log());
        assertTrue(happened("staffOffDuty"), log());
        until("12:10");
        assertNull(m.relay.heldAt);
        until("12:50");
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    void staff(String hours) throws Exception {
        Path f = repo.resolve("relay-hubs/relay-demo.yaml");
        Files.writeString(f, Files.readString(f).replace("08:00-20:00", hours));
        platform.reset(TUESDAY.with(LocalTime.of(11, 0)));
        assertEquals(List.of(), platform.configErrors());
    }

    @Test
    void warnsWhenThePartnerIsLate() {
        Mission m = order(new Request("relay-sejong-demo", SHOP, DOOR, 3.0, "S", null, "pin", 120, "robotBoarding", false));
        while (m.task("trunk-approach-1").state != TaskState.COMPLETED) platform.advance(1);
        platform.fault("DR-11", true); // PBV가 온 뒤 서쪽 로봇이 모두 고장 나, 동쪽 로봇이 먼 길을 걸어온다
        platform.fault("DR-12", true);
        until("12:40");
        assertEquals(1, events.after(0).stream().filter(e -> e.message().contains("상대를 5분 넘게 기다림")).count(), log());
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    @Test
    void holdStopsEveryVehicleAndResumeContinues() {
        Mission m = order(parcel("robotBoarding"));
        while (m.task("first-to-hub-1").state != TaskState.RUNNING) platform.advance(1);
        platform.hold(m.id); // 보류하면 모두 멈추고, 재개하면 이어서 간다
        platform.advance(600);
        assertEquals(State.SUSPENDED, m.state);
        platform.resume(m.id);
        until("12:40");
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    @Test
    void missionsQueueForTheSameFleet() {
        List<Mission> all = java.util.stream.IntStream.range(0, 5).mapToObj(i -> order(new Request("relay-sejong-demo", SHOP, DOOR, 1.0, "S", null, "pin", 400, null, false))).toList();
        platform.advance(60);
        assertFalse(happened("noCandidate"));
        platform.advance(3600 * 6);
        assertTrue(all.stream().allMatch(m -> m.delivery.result == Result.DELIVERED), log());
        allHome();
    }

    @Test
    void cancelWaitsUntilTheRobotLeavesThePbv() {
        Mission m = order(parcel("robotBoarding"));
        while (m.relay.ridingIn == null) platform.advance(1);
        platform.cancel(m.id);
        assertFalse(m.state.isFinal());
        assertThrows(IllegalArgumentException.class, () -> platform.cancel(m.id));
        while (m.relay.ridingIn != null) platform.advance(1);
        platform.advance(2);
        assertTrue(m.cancelled, log());
        until("13:30");
        assertEquals(State.CANCELLED, m.state, log());
        assertEquals(Result.RETURNED, m.delivery.result, log());
        allHome();
    }

    @Test
    void cancelInThePbvBringsTheParcelBack() {
        Mission m = order(parcel("staffManual"));
        while (m.relay.holder == null || !m.relay.holder.startsWith("PBV")) platform.advance(1);
        platform.advance(60);
        String pbv = m.relay.holder;
        platform.cancel(m.id);
        until("12:30");
        assertEquals(Result.RETURNED, m.delivery.result, log());
        assertEquals(State.CANCELLED, m.state);
        assertTrue(pbv.startsWith("PBV"));
        allHome();
    }

    @Test
    void cancelReportsWhereTheParcelIs() {
        Mission m = order(parcel("staffManual"));
        while (m.relay.heldAt == null) platform.advance(1);
        platform.advance(30); // 적재함을 닫을 때까지
        platform.cancel(m.id);
        assertEquals(State.CANCELLED, m.state);
        assertTrue(events.openAlerts().stream().anyMatch(a -> a.message().contains("서쪽 중계거점에 남아 있어")), log());
        platform.advance(3600);
        allHome();
    }

    @Test
    void refusesWhatTheServiceCannotDo() throws Exception {
        refused(new Request("relay-sejong-demo", SHOP, DOOR, 3.0, "L", null, "pin", 90, null, false), "크기");
        refused(new Request("relay-sejong-demo", null, DOOR, 3.0, "S", null, "pin", 90, null, false), "픽업지를 골라");
        refused(new Request("relay-sejong-demo", SHOP, new Point(9000, 0), 3.0, "S", null, "pin", 90, null, false), "수령지가 서비스 구역 밖");
        refused(new Request("robot-naseong", SHOP, DOOR, 3.0, "S", null, "pin", 90, null, false), "연계 배송 서비스가 아닙니다");
        Path f = repo.resolve("YAML/services/relay-sejong-demo.yaml");
        Files.writeString(f, Files.readString(f).replace("relayHubs: [RH-WEST, RH-EAST]", "relayHubs: [RH-WEST]"));
        platform.reset(TUESDAY.withHour(11));
        refused(parcel("staffManual"), "중계거점이 모자람");
        assertTrue(engine.missions().stream().noneMatch(m -> m.relay != null));
    }

    void refused(Request r, String why) {
        String msg = assertThrows(IllegalArgumentException.class, () -> platform.relay(r)).getMessage();
        assertTrue(msg.contains(why), msg);
    }

    @Test
    void randomRequestsAllEnd() {
        for (int i = 0; i < 12; i++) platform.randomRelay("relay-sejong-demo");
        platform.advance(3600 * 8);
        assertTrue(engine.missions().stream().filter(m -> m.relay != null).allMatch(m -> m.state.isFinal()), log());
        allHome();
    }
}
