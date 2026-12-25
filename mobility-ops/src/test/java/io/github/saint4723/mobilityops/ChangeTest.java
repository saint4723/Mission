package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.NoVehicle;
import io.github.saint4723.mobilityops.web.TrackController;

/** 보낼 차량이 없을 때의 보류와, 진행 중인 요청의 접점 변경, 경유지, 탄 뒤의 취소를 확인한다. */
class ChangeTest extends PlatformTest {
    @Autowired TrackController tracks;

    static final Point A = new Point(1000, 500), B = new Point(2400, 1700), C = new Point(1500, 900);

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    static CallPlanner.Request ride(Point from, Point to) {
        return new CallPlanner.Request("drt-sejong-north", from, to, 2, null);
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    Mission call() {
        return find(platform.call(ride(A, B)));
    }

    Mission deliver() {
        return find(platform.order(new DeliveryPlanner.Request("robot-naseong", "base-naseong", null, new Point(600, 400), 1.0, "S", "ambient", "pin", 60, false)));
    }

    void untilBoarded(Mission m) {
        for (int i = 0; i < 3600 && !m.call.onboard; i++) platform.advance(1);
        assertTrue(m.call.onboard);
    }

    void finish(Mission m) {
        for (int i = 0; i < 7200 && !m.state.isFinal(); i++) platform.advance(1);
        assertTrue(m.state.isFinal(), m.state.toString());
    }

    boolean told(Mission m, String text) {
        return tracks.track(m.request().token).getBody().messages().stream().anyMatch(x -> x.text().contains(text));
    }

    @Test
    void waitsForAVehicleWhenTheCustomerAgrees() {
        platform.fault("PBV-01", true);
        platform.fault("PBV-02", true);
        assertThrows(NoVehicle.class, () -> platform.call(ride(A, B)));
        Mission m = find(platform.call(ride(A, B), true));
        assertTrue(m.call.onHold);
        platform.advance(300);
        assertNull(m.tasks.getFirst().agentId);
        platform.fault("PBV-01", false);
        platform.advance(2);
        assertEquals("PBV-01", m.tasks.getFirst().agentId);
        assertFalse(m.call.onHold);
        assertTrue(told(m, "PBV-01가 배차됨"));
        finish(m);
        assertEquals(Result.DELIVERED, m.call.result);
        assertTrue(Math.abs(Duration.between(m.call.deadline, m.call.boardedAt).toSeconds() - 46) < 60);
    }

    @Test
    void givesUpHoldingAfterHalfAnHour() {
        platform.fault("PBV-01", true);
        platform.fault("PBV-02", true);
        Mission m = find(platform.call(ride(A, B), true));
        platform.advance(29 * 60);
        assertFalse(m.state.isFinal());
        platform.advance(2 * 60);
        assertTrue(m.state.isFinal());
        assertNotEquals(State.COMPLETED, m.state);
    }

    @Test
    void movesTheDropoffWhileRiding() {
        Mission m = call();
        untilBoarded(m);
        platform.advance(30);
        platform.change(m.id, "destination", C, false);
        assertTrue(told(m, "내릴 곳을 바꿈"));
        String car = m.tasks.getFirst().agentId;
        while (m.call.result == null) platform.advance(1);
        assertEquals(C.x(), fleet.state(car).x(), 2);
        assertEquals(C.y(), fleet.state(car).y(), 2);
        assertEquals(Result.DELIVERED, m.call.result);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "destination", B, false)); // 끝난 뒤에는 바꿀 수 없다
    }

    @Test
    void movesThePickupBeforeBoardingOnly() {
        Mission m = call();
        platform.advance(20);
        platform.change(m.id, "pickup", C, false);
        untilBoarded(m);
        assertEquals(C.x(), fleet.state(m.tasks.getFirst().agentId).x(), 2);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "pickup", A, false));
        finish(m);
        assertEquals(Result.DELIVERED, m.call.result);
    }

    @Test
    void refusesPlacesOutsideTheArea() {
        Mission m = call();
        platform.advance(5);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "destination", new Point(90000, 90000), false));
        assertEquals(B.x(), m.call.destX);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "anything", C, false));
    }

    @Test
    void stopsOnTheWay() {
        Mission m = call();
        untilBoarded(m);
        platform.change(m.id, "via", C, true);
        finish(m);
        assertEquals(Result.DELIVERED, m.call.result);
        assertTrue(happened("viaDone"));
        assertEquals(1, events.after(0).stream().filter(e -> e.type().equals("passengersAlighted")).count());
    }

    @Test
    void allowsOnlyThreeStops() {
        Mission m = call();
        for (int i = 0; i < 3; i++) platform.change(m.id, "via", C, false);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "via", C, false));
        finish(m);
        assertEquals(Result.DELIVERED, m.call.result);
        assertEquals(3, events.after(0).stream().filter(e -> e.type().equals("viaDone")).count());
    }

    @Test
    void cancellingAfterBoardingLetsThemOffNearby() {
        Mission m = call();
        untilBoarded(m);
        platform.change(m.id, "via", C, false);
        platform.advance(30);
        String car = m.tasks.getFirst().agentId;
        double x = fleet.state(car).x(), y = fleet.state(car).y();
        Instant asked = platform.now();
        platform.cancel(m.id);
        while (m.call.result == null) platform.advance(1);
        assertEquals(Result.ALIGHTED, m.call.result);
        assertTrue(Math.hypot(fleet.state(car).x() - x, fleet.state(car).y() - y) < 200);
        assertTrue(Duration.between(asked, m.call.finishedAt).toMinutes() < 5);
        assertFalse(happened("viaDone"));
        finish(m);
    }

    @Test
    void cancellingWhileTheDoorClosesAlsoLetsThemOff() {
        Mission m = call();
        untilBoarded(m); // 아직 문이 닫히는 중
        platform.cancelByCustomer(m.id);
        assertTrue(told(m, "하고 있는 인계가 끝나면"));
        while (m.call.result == null) platform.advance(1);
        assertEquals(Result.ALIGHTED, m.call.result);
        finish(m);
    }

    @Test
    void anUnopenedStopIsSkipped() {
        Mission m = call();
        untilBoarded(m);
        platform.change(m.id, "via", C, false);
        platform.person(m.id, SimulatorLink.Person.ABSENT);
        finish(m);
        assertTrue(happened("viaSkipped"));
        assertFalse(happened("viaDone"));
        assertEquals(Result.DELIVERED, m.call.result);
    }

    @Test
    void theCustomerOpensTheDoorAtAStop() {
        Mission m = call();
        untilBoarded(m);
        platform.change(m.id, "via", C, false);
        platform.person(m.id, SimulatorLink.Person.ABSENT);
        assertThrows(IllegalArgumentException.class, () -> platform.openByCustomer(m.id, "via-1"));
        while (m.contacts.get("via-1").phase != Mission.Contact.Phase.ARRIVED) platform.advance(1);
        platform.openByCustomer(m.id, "via-1");
        finish(m);
        assertTrue(happened("viaDone"));
        assertEquals(Result.DELIVERED, m.call.result);
    }

    @Test
    void movesTheDeliveryAndRenewsTheCode() {
        Mission m = deliver();
        platform.advance(120);
        String before = m.contacts.get("destination").code;
        platform.change(m.id, "destination", new Point(500, 300), false);
        assertNotEquals(before, m.contacts.get("destination").code);
        assertTrue(told(m, "받는 곳을 바꿈"));
        while (m.delivery.result == null) platform.advance(1);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertEquals(500, fleet.state(m.tasks.getFirst().agentId).x(), 2);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "pickup", A, false));
    }
}
