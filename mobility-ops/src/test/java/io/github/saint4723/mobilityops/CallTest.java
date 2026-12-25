package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.mission.CallPlanner.Request;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;

/** 예시 호출형 서비스(drt-sejong-north, PBV 2대)에 호출을 넣어 탑승, 하차, 예약, 고장, 거절을 확인한다. 차량은 1분에 약 500m를 간다. */
class CallTest extends PlatformTest {
    static final Point A = new Point(1000, 500), B = new Point(2400, 1700);

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    static Request now(int people) {
        return new Request("drt-sejong-north", A, B, people, null);
    }

    static Request at(String hhmm) {
        return new Request("drt-sejong-north", A, B, 2, TUESDAY.with(LocalTime.parse(hhmm)));
    }

    Mission call(Request r) {
        return find(platform.call(r));
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    static String car(Mission m) {
        return m.tasks.getFirst().agentId;
    }

    static Instant kst(String hhmm) {
        return PlatformService.kst(TUESDAY.with(LocalTime.parse(hhmm)));
    }

    void home(String agent) {
        var s = fleet.state(agent);
        assertEquals(-300, s.x(), 1);
        assertEquals(-150, s.y(), 1);
        assertFalse(engine.busy(agent));
    }

    /** 승객이 탈 때까지 시계를 보낸다 */
    void untilBoarded(Mission m) {
        for (int i = 0; i < 3600 && !m.call.onboard; i++) platform.advance(1);
        assertTrue(m.call.onboard);
    }

    @Test
    void carriesOneParty() {
        Mission m = call(now(3));
        Instant promised = m.call.deadline;
        until("13:02");
        assertEquals(State.RUNNING, m.state);
        until("13:15");
        assertEquals(State.COMPLETED, m.state);
        assertEquals(Result.DELIVERED, m.call.result);
        // 사람을 확인하고 문을 열어 태우는 시간 45초쯤을 빼면 약속한 시각에 도착했다
        assertTrue(Math.abs(Duration.between(promised, m.call.boardedAt).toSeconds() - 46) < 15, promised + " " + m.call.boardedAt);
        assertTrue(events.openAlerts().isEmpty());
        assertFalse(happened("deadlineRisk"));
        until("13:30");
        home(car(m)); // 다음 호출이 없으면 거점에서 기다린다
        var before = fleet.state("PBV-01");
        until("14:30");
        assertEquals(before.x(), fleet.state("PBV-01").x()); // 호출이 없으면 움직이지 않는다
    }

    @Test
    void movesTheStopOutOfNoStopZones() {
        // 세종시청 앞 교차로: (-80, -80)에서 (80, 80)까지
        Mission m = call(new Request("drt-sejong-north", new Point(60, 0), new Point(0, 70), 1, null));
        assertEquals(85, m.call.pickupX, 0.01);
        assertEquals(0, m.call.pickupY, 0.01);
        assertEquals(25, m.call.pickupMovedM);
        assertEquals(85, m.call.destY, 0.01);
        Mission free = call(now(1));
        assertEquals(0, free.call.pickupMovedM);
        assertEquals(1000, free.call.pickupX);
    }

    @Test
    void reservationWaitsForTheTime() {
        Mission m = call(at("14:00"));
        until("13:40");
        assertEquals(State.PLANNED, m.state);
        assertNull(car(m));
        platform.reloadConfig(); // 설정을 다시 읽어도 예약은 남는다
        until("13:59");
        assertNotNull(car(m));
        assertFalse(m.call.onboard);
        until("14:02");
        assertTrue(m.call.onboard);
        assertFalse(m.call.boardedAt.isBefore(kst("14:00")));
        until("14:20");
        assertEquals(State.COMPLETED, m.state);
        assertFalse(happened("deadlineRisk"));
    }

    @Test
    void thirdCallWaitsForTheFirstFreeVehicle() {
        Mission a = call(now(1)), b = call(now(1));
        Mission c = call(new Request("drt-sejong-north", B, A, 1, null));
        assertTrue(c.call.deadline.isAfter(a.call.deadline));
        until("13:03");
        assertNotEquals(car(a), car(b));
        assertNull(car(c));
        until("13:40");
        assertTrue(List.of(a, b, c).stream().allMatch(m -> m.call.result == Result.DELIVERED));
        assertFalse(happened("deadlineRisk"));
        assertTrue(c.call.boardedAt.isBefore(c.call.latestPickup.plusSeconds(120)));
        // 더 받으면 최대 대기 15분을 넘긴다
        platform.reset(TUESDAY.withHour(13));
        List<Mission> all = new ArrayList<>();
        String refused = null;
        while (refused == null && all.size() < 20) {
            try {
                all.add(call(now(1)));
            } catch (IllegalArgumentException e) {
                refused = e.getMessage();
            }
        }
        assertNotNull(refused);
        assertTrue(refused.contains("15분 안에 갈 수 있는 차량이 없습니다 (가장 빠른 차량이 약"), refused);
        until("14:30");
        assertTrue(all.size() >= 2 && all.stream().allMatch(m -> m.call.result == Result.DELIVERED && !m.call.riskNotified), "받은 호출은 약속대로 태운다");
    }

    @Test
    void otherVehicleComesBeforeBoarding() {
        Mission m = call(now(2));
        until("13:01");
        String broken = car(m);
        platform.fault(broken, true);
        assertNotEquals(broken, car(m));
        assertTrue(events.after(0).stream().anyMatch(e -> e.message().contains("가 대신 감, 도착 예상")));
        until("13:30");
        assertEquals(Result.DELIVERED, m.call.result);
    }

    @Test
    void passengersMoveToTheOtherVehicle() {
        Mission m = call(now(2));
        untilBoarded(m);
        platform.advance(60);
        String broken = car(m);
        double x = fleet.state(broken).x(), y = fleet.state(broken).y();
        platform.fault(broken, true);
        assertEquals(broken, car(m)); // 승객이 고르기를 기다린다
        platform.chooseByPassenger(m.id, Mission.Choice.REASSIGN);
        platform.advance(1);
        String other = car(m);
        assertNotEquals(broken, other);
        assertTrue(m.call.stranded && !m.call.onboard);
        assertThrows(IllegalArgumentException.class, () -> platform.cancel(m.id));
        // 고쳐져도 승객이 옮겨 탈 때까지 그 자리에 있는다
        platform.advance(20);
        platform.fault(broken, false);
        platform.advance(60);
        assertEquals(x, fleet.state(broken).x());
        untilBoarded(m);
        assertEquals(x, fleet.state(other).x(), 1);
        assertEquals(y, fleet.state(other).y(), 1);
        until("13:40");
        assertEquals(Result.DELIVERED, m.call.result);
        home(broken);
        home(other);
        assertTrue(events.openAlerts().isEmpty());
    }

    @Test
    void repairedWithPassengersOnboardContinues() {
        platform.fault("PBV-02", true); // 대신할 차량이 없다
        Mission m = call(now(2));
        untilBoarded(m);
        platform.advance(60);
        platform.fault("PBV-01", true);
        platform.advance(120);
        assertEquals(State.REPLANNING, m.state);
        platform.fault("PBV-01", false);
        assertTrue(m.call.onboard && !m.call.stranded);
        until("13:30");
        assertEquals(Result.DELIVERED, m.call.result);
        assertEquals(1, events.after(0).stream().filter(e -> e.type().equals("passengersBoarded")).count());
    }

    @Test
    void alertsWhenPassengersAreStuck() {
        platform.fault("PBV-02", true);
        Mission m = call(now(2));
        untilBoarded(m);
        platform.advance(60);
        platform.fault("PBV-01", true);
        platform.advance(13 * 60); // 고르지 않으면 2분 뒤부터 다른 차량을 찾는다
        assertEquals(State.FAILED, m.state);
        assertTrue(events.openAlerts().stream().anyMatch(a -> a.message().contains("승객이 차량 안에")));
    }

    @Test
    void faultAtAnyMomentEndsTheMission() {
        for (int sec = 20; sec < 1000; sec += 40) {
            platform.reset(TUESDAY.withHour(13));
            Mission m = call(now(2));
            platform.advance(sec);
            String broken = car(m);
            platform.fault(broken, true);
            platform.advance(sec % 3 * 45);
            if (car(m) != null && !car(m).equals(broken) && sec % 80 == 20) { // 대체 차량까지 고장
                platform.fault(car(m), true);
                platform.fault(broken, false);
            }
            until("14:00");
            assertTrue(m.state.isFinal(), sec + "초에 고장: " + m.state);
            assertNotNull(m.call.result, sec + "초에 고장");
            platform.fault("PBV-01", false);
            platform.fault("PBV-02", false);
            until("14:20");
            home("PBV-01");
            home("PBV-02");
        }
    }

    @Test
    void restartKeepsPassengers() {
        Mission m = call(now(2));
        Mission later = call(at("15:00"));
        untilBoarded(m);
        platform.close();
        engine.clear();
        platform.restartForTest();
        assertTrue(find(m.id).call.onboard);
        until("15:30");
        assertEquals(Result.DELIVERED, find(m.id).call.result);
        assertEquals(Result.DELIVERED, find(later.id).call.result);
    }

    @Test
    void givesUpAReservationWithoutVehicles() {
        Mission m = call(at("14:00"));
        platform.fault("PBV-01", true);
        platform.fault("PBV-02", true);
        until("13:50");
        assertFalse(happened("noCandidate"));
        until("13:58");
        assertTrue(happened("noCandidate"));
        until("14:10");
        assertTrue(happened("deadlineRisk"));
        until("14:16");
        assertEquals(State.FAILED, m.state);
    }

    @Test
    void refusesWhatTheServiceCannotDo() throws Exception {
        refused(now(5), "4명까지");
        refused(now(0), "인원");
        refused(new Request("drt-sejong-north", null, B, 1, null), "탑승지를 골라");
        refused(new Request("drt-sejong-north", A, new Point(9000, 0), 1, null), "하차지가 서비스 구역 밖");
        refused(new Request("drt-sejong-north", A, A, 1, null), "너무 가깝");
        refused(at("12:00"), "이미 지났습니다");
        refused(at("23:00"), "운영 시간이 아닙니다 (그날 07:00~22:00)");
        refused(new Request("drt-sejong-north", A, B, 1, LocalDateTime.parse("2027-03-04T10:00")), "24시간 뒤까지만");
        refused(new Request("robot-naseong", A, B, 1, null), "호출형 서비스가 아닙니다");
        platform.fault("PBV-01", true);
        platform.fault("PBV-02", true);
        refused(now(1), "갈 수 있는 차량이 없습니다");
        platform.reset(TUESDAY.withHour(8)); // 오전에는 노선에 배정되어 있다
        refused(now(1), "배정된 차량이 없습니다");
        Path f = repo.resolve("YAML/services/drt-sejong-north.yaml");
        Files.writeString(f, Files.readString(f).replace("advanceBookingMin: 1440", "advanceBookingMin: 0"));
        platform.reset(TUESDAY.withHour(13));
        refused(at("14:00"), "예약을 받지 않습니다");
        assertTrue(engine.missions().stream().allMatch(m -> m.call == null));
    }

    void refused(Request r, String why) {
        String msg = assertThrows(IllegalArgumentException.class, () -> platform.call(r)).getMessage();
        assertTrue(msg.contains(why), msg);
    }

    /** 받은 호출은 약속한 시각을 지켜 모두 태운다. 차례가 어긋나는 일은 가끔만 생기므로 여러 번 돌려 본다 */
    @RepeatedTest(15)
    void randomCallsEnd() {
        int taken = 0;
        for (int i = 0; i < 60; i++) {
            try {
                platform.randomCall("drt-sejong-north");
                taken++;
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage().contains("분 안에 갈 수 있는"), e.getMessage());
            }
            platform.advance(120);
        }
        assertTrue(taken > 10, taken + "건");
        until("16:00");
        for (Mission m : engine.missions()) {
            if (m.call == null) continue;
            assertEquals(Result.DELIVERED, m.call.result, m.id);
            assertFalse(m.call.riskNotified, m.id);
            // 타는 데 걸리는 1분을 빼고 약속보다 2분 넘게 늦지 않는다
            assertFalse(m.call.boardedAt.isAfter(m.call.deadline.plusSeconds(180)), m.id + " 약속 " + m.call.deadline + " 탑승 " + m.call.boardedAt);
        }
    }

    /** 관제 화면은 예약한 탑승 시각이 아니라 요청을 받은 때를 보여 준다 */
    @Test
    void remembersWhenTheRequestCameIn() {
        Mission booked = call(at("14:30"));
        assertEquals(kst("13:00"), booked.call.requestedAt);
        platform.advance(600);
        assertEquals(kst("13:10"), call(now(1)).call.requestedAt);
        platform.reloadConfig();
        assertEquals(kst("13:00"), find(booked.id).call.requestedAt);
    }
}
