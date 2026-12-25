package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.engine.SeatBook;
import io.github.saint4723.mobilityops.engine.SeatBook.Ask;
import io.github.saint4723.mobilityops.engine.SeatBook.Leg;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.Reservation;
import io.github.saint4723.mobilityops.mission.Reservation.RideState;

/** 출발 보류, 결행, 임시편, 차량 교체와 고장 난 운행편의 처분을 확인한다. */
class RunChangeTest extends PlatformTest {
    static final String LINE = SeatTest.LINE, T0700 = SeatTest.T0700, T0715 = SeatTest.T0715;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        Path f = repo.resolve("YAML/fleet/sejong-fleet.yaml"); // 비 오는 날에도 투입할 수 있는 예비 차량 한 대
        Files.writeString(f, Files.readString(f).replace("timeOfDay: [day], weather: [clear], maxSpeedKph: 40", "timeOfDay: [day], weather: [clear, rain], maxSpeedKph: 40"));
        platform.reset(TUESDAY);
        until("06:25");
        assertEquals(List.of(), platform.configErrors());
    }

    Reservation book(String trip, int from, int to) {
        return platform.bookSeat(new Ask(List.of(new Leg(trip, from, to)), null, null, false));
    }

    SeatBook.Offer offer(String trip) {
        return platform.seatOffers(LINE, TUESDAY.toLocalDate()).stream().filter(o -> o.run().key().equals(trip)).findFirst().orElseThrow();
    }

    String spare() {
        return "PBV-03";
    }

    Incident incident(String agent) {
        return platform.incidents().stream().filter(i -> i.agentId.equals(agent)).findFirst().orElse(null);
    }

    /** 운행편이 정류장 사이를 달릴 때까지 보낸다 */
    void untilDriving(String trip) {
        until("07:00");
        for (int i = 0; i < 900 && (engine.run(trip).departed() < 1 || engine.run(trip).at() >= 0); i++) platform.advance(1);
        assertEquals(-1, engine.run(trip).at());
    }

    @Test
    void somethingInTheDoorHoldsTheDeparture() {
        Reservation v = book(T0700, 1, 3);
        until("06:59");
        String car = engine.run(T0700).agentId();
        platform.jam(car, true);
        until("07:02");
        assertEquals(0, engine.run(T0700).departed());
        assertTrue(incident(car).hold());
        assertTrue(SeatTest.told(v, "출발이 늦어지고 있습니다"));
        assertFalse(incident(car).proposed);
        until("07:06");
        assertTrue(incident(car).proposed, "5분 넘게 풀리지 않으면 처분을 정하게 한다");
        platform.jam(car, false);
        until("07:08");
        assertEquals(1, engine.run(T0700).departed());
        assertNull(incident(car));
        until("08:00");
        assertEquals(TripState.COMPLETED, engine.run(T0700).trip().state);
        assertEquals(RideState.DONE, v.rides.getFirst().state);
    }

    @Test
    void operatorHoldsAndReleases() {
        until("06:58");
        String car = engine.run(T0700).agentId();
        assertThrows(IllegalArgumentException.class, () -> platform.holdDeparture(car, " "));
        assertThrows(IllegalArgumentException.class, () -> platform.holdDeparture(spare(), "까닭"));
        platform.holdDeparture(car, "정류장에 휠체어 승객이 오고 있음");
        until("07:03");
        assertEquals(0, engine.run(T0700).departed());
        platform.intervene(incident(car).no, "resolve", "");
        until("07:05");
        assertEquals(1, engine.run(T0700).departed());
        until("13:00");
        assertEquals(TripState.COMPLETED, engine.run(T0700).trip().state);
    }

    @Test
    void cancelledRunMovesPassengersToTheNextOne() {
        Reservation v = book(T0700, 0, 2);
        until("06:40");
        platform.cancelRun(T0700, "승객이 없음");
        until("06:42");
        assertEquals(TripState.CANCELLED, engine.run(T0700).trip().state);
        assertEquals("결행", offer(T0700).closed());
        assertEquals(T0715, v.rides.getFirst().trip);
        assertTrue(SeatTest.told(v, "결행되어"));
        assertThrows(IllegalArgumentException.class, () -> book(T0700, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> platform.cancelRun(T0700, null));
        until("13:00");
        assertEquals(RideState.DONE, v.rides.getFirst().state);
        assertEquals(13, engine.missions().iterator().next().trips.stream().filter(t -> t.state == TripState.COMPLETED).count());
    }

    @Test
    void cancelledRunWithNoRoomNextEndsTheBooking() {
        Reservation v = book(LINE + "/20270302-0945", 0, 2);
        platform.cancelRun(LINE + "/20270302-0945", null);
        platform.advance(20);
        assertEquals(RideState.ENDED, v.rides.getFirst().state);
        assertTrue(SeatTest.told(v, "옮길 수 있는 다음 운행편이 없습니다"));
    }

    @Test
    void extraRunTakesTheWaitingPassengersFirst() {
        int seats = offer(T0700).run().capacity();
        for (int i = 0; i < seats; i++) book(T0700, 0, 2);
        Reservation waiting = book(T0700, 0, 2);
        assertThrows(IllegalArgumentException.class, () -> platform.addRun(LINE, LocalTime.of(5, 0), spare()));
        assertThrows(IllegalArgumentException.class, () -> platform.addRun(LINE, LocalTime.of(7, 5), engine.run(T0700).trip().agentId));
        platform.addRun(LINE, LocalTime.of(7, 5), spare());
        Reservation.Ride r = waiting.rides.getFirst();
        assertEquals(RideState.CONFIRMED, r.state);
        assertTrue(r.trip.startsWith(LINE + "/20270302-0705+"), r.trip);
        assertTrue(SeatTest.told(waiting, "임시편이 추가되었습니다"));
        until("08:00");
        assertEquals(RideState.DONE, r.state);
        assertEquals(TripState.COMPLETED, engine.run(r.trip).trip().state);
        assertEquals(TripState.COMPLETED, engine.run(T0700).trip().state);
    }

    @Test
    void anotherVehicleTakesTheSameRun() {
        Reservation v = book(T0700, 0, 2);
        String before = engine.run(T0700).trip().agentId, car = spare();
        platform.replaceVehicle(T0700, car);
        platform.advance(1);
        assertEquals(car, engine.run(T0700).trip().agentId);
        assertEquals(1, platform.seatOffers(LINE, TUESDAY.toLocalDate()).stream().filter(o -> o.run().key().equals(T0700)).count());
        until("08:00");
        assertEquals(RideState.DONE, v.rides.getFirst().state);
        assertEquals(car, v.rides.getFirst().agentId);
        until("13:00");
        assertTrue(engine.missions().stream().allMatch(m -> m.state.isFinal()));
        assertTrue(engine.missions().iterator().next().trips.stream().anyMatch(t -> before.equals(t.agentId) && t.state == TripState.COMPLETED));
        assertThrows(IllegalArgumentException.class, () -> platform.replaceVehicle(T0700, before));
    }

    @Test
    void operatorEndsABrokenRunAndPassengersAreToldToGetOff() {
        Reservation on = book(T0700, 0, 4), later = book(T0700, 3, 4);
        untilDriving(T0700);
        String car = engine.run(T0700).agentId();
        assertEquals(RideState.BOARDED, on.rides.getFirst().state);
        platform.fault(car, true);
        platform.advance(1);
        Incident i = incident(car);
        var stopped = platform.stopped(i);
        assertEquals(T0700, stopped.run().trip().key);
        assertNotNull(stopped.chooseBy());
        platform.intervene(i.no, "run-cancel", "");
        platform.advance(30);
        assertEquals(TripState.INTERRUPTED, engine.run(T0700).trip().state);
        assertEquals(RideState.ENDED, on.rides.getFirst().state);
        assertTrue(SeatTest.told(on, "운행을 여기서 마칩니다"));
        assertNotEquals(T0700, later.rides.getFirst().trip);
        until("14:00");
        assertTrue(engine.missions().stream().allMatch(m -> m.state.isFinal()));
    }

    @Test
    void operatorWaitsForTheRepair() {
        untilDriving(T0700);
        String car = engine.run(T0700).agentId();
        platform.fault(car, true);
        platform.advance(1);
        platform.intervene(incident(car).no, "run-continue", "");
        platform.advance(300);
        assertEquals(car, engine.run(T0700).agentId());
        assertFalse(happened("reassigned"));
        platform.fault(car, false);
        until("08:30");
        assertEquals(TripState.COMPLETED, engine.run(T0700).trip().state);
    }

    @Test
    void lateRunShortensItsStops() {
        until("06:59");
        String car = engine.run(T0700).agentId();
        platform.holdDeparture(car, "시험");
        until("07:04");
        platform.intervene(incident(car).no, "resolve", "");
        var visits = engine.run(T0700).trip().visits;
        until("08:10");
        Mission.Trip t = engine.run(T0700).trip();
        assertEquals(TripState.COMPLETED, t.state);
        Instant planned = visits.getLast().arrive();
        assertTrue(platform.now().isAfter(planned));
    }

    @Test
    void routeVehicleChangesItsForm() {
        until("07:10");
        String car = engine.run(T0700).agentId();
        assertEquals(VehicleState.Form.ROUTE, fleet.state(car).form());
        until("13:00");
        assertFalse(happened("formSilent"));
    }
}
