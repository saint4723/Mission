package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.TemplateExpander;

/** 호출한 승객이 나타나지 않을 때 */
class NoShowTest extends PlatformTest {
    static final Point HERE = new Point(900, 700), THERE = new Point(1800, 1200);
    @Autowired SimulatorLink sim;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
    }

    Mission call(LocalDateTime at, boolean absent) {
        String id = platform.call(new CallPlanner.Request("drt-sejong-north", HERE, THERE, 1, at, absent));
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    String log() {
        return events.after(0).stream().map(e -> e.at() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    void finish(Mission m) {
        for (int i = 0; i < 7200 && !m.state.isFinal(); i++) platform.advance(1);
        assertTrue(m.state.isFinal(), log());
    }

    long waited(Mission m, Instant from) {
        return Duration.between(from, m.call.finishedAt).toSeconds();
    }

    @Test
    void theCarLeavesAfterTheWaitAndTakesTheNextCall() {
        Mission m = call(null, true);
        String car = null;
        while (m.call.arrivedAt == null) platform.advance(1);
        car = m.tasks.getFirst().agentId;
        finish(m);
        assertEquals(Result.NO_SHOW, m.call.result);
        assertEquals(State.COMPLETED, m.state);
        assertNull(m.call.boardedAt);
        assertEquals(300, waited(m, m.call.arrivedAt.isAfter(m.call.deadline) ? m.call.arrivedAt : m.call.deadline), 5);
        assertFalse(engine.busy(car));
        platform.advance(1);
        assertEquals(VehicleState.Mode.MOVING, fleet.state(car).mode()); // 거점으로 돌아가며 다음 호출을 받는다
        assertTrue(happened("passengerNoShow"));
        assertTrue(events.after(0).stream().noneMatch(e -> e.type().equals("taskFailed")), log());
        Mission next = call(null, false);
        platform.advance(2);
        assertEquals(car, next.tasks.getFirst().agentId); // 바로 옆에 있는 그 차량이 간다
        finish(next);
        assertEquals(Result.DELIVERED, next.call.result, log());
    }

    @Test
    void anEarlyCarCountsFromThePromisedTime() {
        LocalDateTime at = TUESDAY.withHour(14);
        Mission m = call(at, true);
        finish(m);
        assertTrue(m.call.arrivedAt.isBefore(PlatformService.kst(at)), log());
        assertEquals(300, waited(m, PlatformService.kst(at)), 5);
        Mission shown = call(TUESDAY.withHour(15), false);
        finish(shown);
        assertEquals(Result.DELIVERED, shown.call.result);
        assertFalse(shown.call.boardedAt.isBefore(PlatformService.kst(TUESDAY.withHour(15))));
    }

    @Test
    void aPassengerWhoNeedsTimeGetsThreeMoreMinutes() {
        String id = platform.call(new CallPlanner.Request("drt-sejong-north", HERE, THERE, 1, null, true, Mission.Assist.TIME));
        Mission m = engine.missions().stream().filter(x -> x.id.equals(id)).findFirst().orElseThrow();
        finish(m);
        assertEquals(Result.NO_SHOW, m.call.result);
        assertEquals(480, waited(m, m.call.arrivedAt.isAfter(m.call.deadline) ? m.call.arrivedAt : m.call.deadline), 5);
    }

    @Test
    void theDoorStaysOpenLongerBeforeAnyoneIsAsked() {
        for (Mission.Assist assist : new Mission.Assist[] {null, Mission.Assist.TIME}) {
            String id = platform.call(new CallPlanner.Request("drt-sejong-north", HERE, THERE, 1, null, false, assist));
            sim.person(id, SimulatorLink.Person.SLOW);
            Mission m = engine.missions().stream().filter(x -> x.id.equals(id)).findFirst().orElseThrow();
            Mission.Contact c = m.contacts.get(TemplateExpander.BOARDING);
            for (int i = 0; i < 7200 && !c.told; i++) platform.advance(1);
            assertEquals(assist == null ? 120 : 300, Duration.between(c.openedAt, platform.now()).toSeconds(), 5, log());
            finish(m);
        }
    }

    @Test
    void aWheelchairNeedsACarThatTakesOne() throws Exception {
        CallPlanner.Request q = new CallPlanner.Request("drt-sejong-north", HERE, THERE, 1, null, false, Mission.Assist.WHEELCHAIR);
        assertEquals("이 서비스에는 휠체어로 탈 수 있는 차량이 없습니다", assertThrows(IllegalArgumentException.class, () -> platform.call(q)).getMessage());
        Path f = repo.resolve("YAML/fleet/sejong-fleet.yaml");
        Files.writeString(f, Files.readString(f).replace("passenger.board, passenger.carry]", "passenger.board, passenger.carry, passenger.wheelchair]"));
        platform.reset(TUESDAY.withHour(13));
        String id = platform.call(q);
        Mission m = engine.missions().stream().filter(x -> x.id.equals(id)).findFirst().orElseThrow();
        finish(m);
        assertEquals(Result.DELIVERED, m.call.result, log());
    }

    @Test
    void theServiceDecidesHowLong() throws Exception {
        Path f = repo.resolve("YAML/services/drt-sejong-north.yaml");
        Files.writeString(f, Files.readString(f).replace("  maxWaitMin: 15", "  maxWaitMin: 15\n  boardingWaitMin: 12"));
        platform.reset(TUESDAY.withHour(13));
        Mission m = call(null, true);
        finish(m);
        assertEquals(720, waited(m, m.call.arrivedAt.isAfter(m.call.deadline) ? m.call.arrivedAt : m.call.deadline), 5);
        assertTrue(log().contains("12분 동안 나타나지 않아"));
    }

    @Test
    void aFaultWhileWaitingSendsAnotherCarThatWaitsAgain() {
        Mission m = call(null, true);
        while (m.call.arrivedAt == null) platform.advance(1);
        platform.advance(100);
        String broken = m.tasks.getFirst().agentId;
        platform.fault(broken, true);
        finish(m);
        assertNotEquals(broken, m.tasks.getFirst().agentId);
        assertEquals(Result.NO_SHOW, m.call.result, log());
        assertEquals(300, waited(m, m.call.arrivedAt), 5);
    }

    @Test
    void aRestartKeepsTheWaitGoing() {
        Mission m = call(null, true);
        while (m.call.arrivedAt == null) platform.advance(1);
        platform.advance(120);
        platform.restartForTest();
        Mission back = engine.missions().stream().filter(x -> x.id.equals(m.id)).findFirst().orElseThrow();
        finish(back);
        assertEquals(Result.NO_SHOW, back.call.result, log());
    }

    /** 뒤 호출에는 앞 승객을 끝까지 기다린다고 보고 시각을 약속한다 */
    @Test
    void laterCallsArePromisedAroundTheWait() {
        platform.fault("PBV-02", true);
        Mission m = call(null, true);
        while (m.call.arrivedAt == null) platform.advance(1);
        platform.advance(150);
        Mission next = call(null, false);
        finish(next);
        assertEquals(Result.DELIVERED, next.call.result, log());
        assertTrue(next.call.arrivedAt.getEpochSecond() - next.call.deadline.getEpochSecond() < 30, log());
    }
}
