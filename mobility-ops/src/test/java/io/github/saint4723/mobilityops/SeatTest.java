package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.engine.SeatBook;
import io.github.saint4723.mobilityops.engine.SeatBook.Ask;
import io.github.saint4723.mobilityops.engine.SeatBook.Leg;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Reservation;
import io.github.saint4723.mobilityops.mission.Reservation.RideState;

/** 노선의 시각표, 좌석 예약, 대기와 승계, 승하차와 미탑승을 확인한다. */
class SeatTest extends PlatformTest {
    static final String LINE = "pbv-weekday-commute", T0700 = LINE + "/20270302-0700", T0715 = LINE + "/20270302-0715";

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY);
        assertEquals(List.of(), platform.configErrors());
    }

    Reservation book(String trip, int from, int to) {
        return platform.bookSeat(new Ask(List.of(new Leg(trip, from, to)), null, null, false));
    }

    SeatBook.Offer offer(String trip) {
        return platform.seatOffers(LINE, TUESDAY.toLocalDate()).stream().filter(o -> o.run().key().equals(trip)).findFirst().orElseThrow();
    }

    static boolean told(Reservation v, String text) {
        return v.notices.stream().anyMatch(n -> n.text().contains(text));
    }

    @Test
    void everyStopHasATimeAndTheVehicleLeavesOnCommand() {
        var visits = offer(T0700).run().visits();
        assertNull(visits.getLast().depart());
        for (int i = 1; i < visits.size() - 1; i++) {
            assertTrue(visits.get(i).depart().isAfter(visits.get(i).arrive()));
            assertEquals(0, visits.get(i).depart().getEpochSecond() % 60);
        }
        Mission m = engine.missions().iterator().next();
        List<Step> waits = m.tasks.stream().flatMap(t -> t.steps.stream()).filter(s -> s.type() == Step.Type.WAIT_DEPART && s.trip() == 2).toList();
        assertEquals(visits.stream().limit(visits.size() - 1).map(v -> v.depart()).toList(), waits.stream().map(Step::until).toList());
        // 어느 정류장도 시각표보다 먼저 떠나지 않고, 1분 넘게 늦지도 않는다
        until("06:59");
        for (int left = 0; engine.run(T0700).trip().state != Mission.TripState.COMPLETED;) {
            platform.advance(1);
            int now = engine.run(T0700).departed();
            if (now > left && now < visits.size()) {
                var want = visits.get(now - 1).depart();
                assertTrue(platform.now().isAfter(want) && platform.now().isBefore(want.plusSeconds(62)), now + "번째 정류장: " + want + " " + platform.now());
            }
            left = now;
        }
    }

    @Test
    void passengerRidesFromStopToStop() {
        Reservation v = book(T0700, 1, 3);
        Reservation.Ride r = v.rides.getFirst();
        assertEquals(RideState.CONFIRMED, r.state);
        assertEquals(offer(T0700).run().capacity() - 1, offer(T0700).left());
        assertEquals(1, engine.missions().size()); // 예약으로 미션이 생기지 않는다
        until("07:12");
        assertNotNull(r.boardedAt);
        assertTrue(!r.boardedAt.isAfter(r.boardAt), "문이 열려 있을 때 탄다");
        until("07:30");
        assertEquals(RideState.DONE, r.state);
        assertNotNull(r.alightedAt);
        for (String text : List.of("예약했습니다", "도착할 예정", "지금 출발해야", "에 도착했습니다", "에 탔습니다", "내릴 때도")) assertTrue(told(v, text), text + " " + v.notices);
        assertEquals("DONE", db.queryForObject("select data -> 'rides' -> 0 ->> 'state' from reservation where run = ? and no = ?", String.class, platform.run(), v.no));
    }

    @Test
    void vehicleDoesNotWaitForAbsentPassenger() {
        Reservation v = platform.bookSeat(new Ask(List.of(new Leg(T0700, 0, 2)), null, null, true));
        until("07:02");
        assertEquals(RideState.NO_SHOW, v.rides.getFirst().state);
        assertTrue(told(v, "미탑승"));
        assertEquals(TUESDAY.toLocalDate().atTime(7, 0).atZone(io.github.saint4723.mobilityops.mission.RouteMissionPlanner.KST).toInstant(), engine.run(T0700).trip().departure);
        assertTrue(engine.run(T0700).trip().actualDeparture.isBefore(engine.run(T0700).trip().departure.plusSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> platform.cancelSeat(v, null));
    }

    @Test
    void fullTripQueuesAndPassesTheSeatInOrder() {
        int seats = offer(T0700).run().capacity();
        Reservation first = book(T0700, 0, 1);
        for (int i = 1; i < seats; i++) book(T0700, 0, 2);
        assertEquals(0, offer(T0700).left());
        Reservation a = book(T0700, 0, 3), b = book(T0700, 0, 3);
        assertEquals(RideState.WAITING, a.rides.getFirst().state);
        assertTrue(told(a, "대기에 올렸습니다"));
        assertEquals(2, offer(T0700).waiting());
        platform.cancelSeat(first, null);
        assertTrue(told(first, "취소했습니다"));
        assertEquals(RideState.CONFIRMED, a.rides.getFirst().state);
        assertTrue(told(a, "배정되었습니다"));
        assertEquals(RideState.WAITING, b.rides.getFirst().state);
        until("07:01");
        assertEquals(RideState.ENDED, b.rides.getFirst().state);
        assertEquals(RideState.BOARDED, a.rides.getFirst().state);
        assertEquals(seats, fleet.state(engine.run(T0700).agentId()).passengers());
    }

    @Test
    void regularBookingNeedsASeatOnEveryDay() {
        Ask weekly = new Ask(List.of(new Leg(T0700, 0, 2)), LocalDate.of(2027, 3, 16), List.of("tue", "thu"), false);
        Reservation v = platform.bookSeat(weekly);
        assertEquals(5, v.rides.size()); // 2, 4, 9, 11, 16일
        assertTrue(v.rides.stream().allMatch(r -> r.state == RideState.CONFIRMED));
        platform.cancelSeat(v, 1); // 하루만 취소
        assertEquals(4, v.rides.stream().filter(r -> r.state == RideState.CONFIRMED).count());
        String thursday = LINE + "/20270304-0700";
        int seats = offer(T0700).run().capacity();
        for (int i = 0; i < seats; i++) book(thursday, 0, 1);
        Reservation late = platform.bookSeat(weekly);
        assertTrue(late.rides.stream().allMatch(r -> r.state == RideState.WAITING), "한 회차라도 만석이면 만석이다");
    }

    @Test
    void roundTripIsOneBooking() {
        Reservation v = platform.bookSeat(new Ask(List.of(new Leg(T0700, 0, 2), new Leg(LINE + "/20270302-0800", 2, 4)), null, null, false));
        assertTrue(v.round);
        assertEquals(2, v.rides.size());
        assertThrows(IllegalArgumentException.class, () -> platform.bookSeat(new Ask(List.of(new Leg(T0700, 0, 2), new Leg(T0700, 2, 4)), null, null, false)));
        assertThrows(IllegalArgumentException.class, () -> book(T0700, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> book("no/20270302-0700", 0, 2));
        assertThrows(IllegalArgumentException.class, () -> book("x/99999999-0700", 0, 2));
    }

    @Test
    void codeIsCheckedAgainstTheLedger() {
        Reservation v = platform.bookSeat(new Ask(List.of(new Leg(T0700, 0, 2)), null, null, true)), other = book(T0715, 0, 2);
        until("06:59");
        String car = engine.run(T0700).agentId();
        assertFalse(platform.presentSeat(car, "x").ok());
        assertFalse(platform.presentSeat(car, other.code).ok());
        assertTrue(happened("boardingDenied"));
        assertTrue(platform.presentSeat(car, v.code).ok());
        assertEquals(RideState.BOARDED, v.rides.getFirst().state);
        until("07:01"); // 확인에 실패한 사람이 있어도 출발은 막지 않는다
        assertEquals(1, engine.run(T0700).departed());
        assertThrows(IllegalArgumentException.class, () -> platform.presentSeat(car, v.code));
    }

    @Test
    void timetableChangeAsksThePassenger() throws Exception {
        Reservation gone = book(LINE + "/20270303-0715", 0, 2), kept = book(LINE + "/20270303-0700", 0, 2), silent = book(LINE + "/20270303-0745", 0, 2);
        Path f = repo.resolve("YAML/services/pbv-weekday-commute.yaml");
        Files.writeString(f, Files.readString(f).replace("headwayMin: 15", "headwayMin: 30"));
        platform.reloadConfig();
        assertEquals(List.of(), platform.configErrors());
        assertNull(kept.rides.getFirst().changeBy);
        assertNotNull(gone.rides.getFirst().changeBy);
        assertTrue(told(gone, "시각표가 바뀌었습니다"));
        assertEquals(RideState.CONFIRMED, gone.rides.getFirst().state); // 대신 옮기지 않는다
        assertThrows(IllegalArgumentException.class, () -> platform.modifySeat(gone, 0, null));
        platform.modifySeat(gone, 0, LINE + "/20270303-0730");
        assertNull(gone.rides.getFirst().changeBy);
        until("23:59");
        platform.advance(6 * 3600 + 3600);
        assertEquals(RideState.CANCELLED, silent.rides.getFirst().state);
        until("23:59");
        platform.advance(3 * 3600);
        assertEquals(RideState.DONE, kept.rides.getFirst().state);
    }

    @Test
    void ledgerSurvivesRestartAndStoppedServiceEndsTheBooking() {
        Reservation v = book(T0700, 0, 2);
        platform.close();
        platform.restartForTest();
        Reservation same = platform.seats().byToken(v.token);
        assertNotSame(v, same);
        assertEquals(RideState.CONFIRMED, same.rides.getFirst().state);
        platform.stopService(LINE);
        assertThrows(IllegalArgumentException.class, () -> book(T0715, 0, 2));
        until("07:16");
        assertTrue(told(same, "아직 떠나지 못했습니다"));
        assertEquals(RideState.ENDED, same.rides.getFirst().state);
    }
}
