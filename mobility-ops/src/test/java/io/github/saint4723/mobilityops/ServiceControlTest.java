package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.web.ApiController;
import io.github.saint4723.mobilityops.web.ApiController.ServiceState;
import io.github.saint4723.mobilityops.web.ApiController.ServiceView;

/** 서비스 하나를 중지하고 다시 시작하는 것 */
class ServiceControlTest extends PlatformTest {
    static final String COMMUTE = "pbv-weekday-commute";
    @Autowired ApiController api;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY);
        assertEquals(List.of(), platform.configErrors());
    }

    ServiceView view(String id) {
        return ((List<?>) api.snapshot(0).get("services")).stream().map(ServiceView.class::cast).filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    List<Mission> commute() {
        return engine.missions().stream().filter(m -> m.serviceId.equals(COMMUTE)).toList();
    }

    long trips(TripState s) {
        return commute().stream().flatMap(m -> m.trips.stream()).filter(t -> t.state == s).count();
    }

    @Test
    void departedTripsFinishAndTheRestAreDropped() {
        until("07:10");
        long departed = commute().getFirst().trips.stream().filter(t -> t.state != TripState.PLANNED).count();
        assertTrue(trips(TripState.RUNNING) > 0);
        platform.stopService(COMMUTE);
        assertEquals(ServiceState.STOPPING, view(COMMUTE).state());
        assertEquals(0, trips(TripState.PLANNED));
        until("09:00");
        Mission m = commute().getFirst();
        assertEquals(State.COMPLETED, m.state);
        assertEquals(departed, trips(TripState.COMPLETED));
        assertEquals(ServiceState.STOPPED, view(COMMUTE).state());
        for (String a : List.of("PBV-01", "PBV-02")) {
            assertFalse(engine.busy(a));
            assertTrue(Math.hypot(fleet.state(a).x() - fleet.agent(a).homeX(), fleet.state(a).y() - fleet.agent(a).homeY()) < 1, a + "는 거점에 있어야 함");
        }
        assertTrue(events.openAlerts().isEmpty());
    }

    @Test
    void aStoppedServiceStaysStoppedAfterTheServerRestartsAndTheNextDay() {
        platform.stopService(COMMUTE);
        assertEquals(List.of(), commute());
        platform.restartForTest();
        assertEquals(ServiceState.STOPPED, view(COMMUTE).state());
        platform.reloadConfig();
        assertEquals(List.of(), commute());
        while (platform.now().isBefore(PlatformService.kst(TUESDAY.plusDays(1).withHour(7)))) platform.advance(600);
        assertEquals(List.of(), commute());
    }

    @Test
    void startingAgainRunsTheRemainingTripsOnce() {
        until("07:10");
        platform.stopService(COMMUTE);
        until("07:40");
        platform.startService(COMMUTE);
        until("13:00");
        List<Mission.Trip> all = commute().stream().flatMap(m -> m.trips.stream()).toList();
        List<Mission.Trip> done = all.stream().filter(t -> t.state == TripState.COMPLETED).toList();
        assertEquals(done.size(), done.stream().map(t -> t.departure).distinct().count());
        assertTrue(all.stream().filter(t -> !t.departure.isBefore(PlatformService.kst(TUESDAY.withHour(7).withMinute(41)))).filter(t -> !t.released).allMatch(t -> t.state == TripState.COMPLETED));
        assertTrue(commute().stream().allMatch(m -> m.state == State.COMPLETED));
    }

    @Test
    void stoppingBeforeTheFirstTripSendsVehiclesHomeAndStartingPlansItAgain() {
        until("06:29");
        assertTrue(engine.busy("PBV-01") || engine.busy("PBV-02"));
        platform.stopService(COMMUTE);
        assertEquals(List.of(), commute());
        assertFalse(engine.busy("PBV-01") || engine.busy("PBV-02"));
        platform.startService(COMMUTE);
        assertEquals(14, commute().getFirst().trips.size());
        until("13:00");
        assertEquals(14, trips(TripState.COMPLETED));
    }

    @Test
    void stoppingAtAnyMomentStillEndsAndCanRestart() {
        for (String at : List.of("06:28", "06:30", "06:46", "07:12", "08:16", "09:59")) {
            platform.reset(TUESDAY);
            until(at);
            platform.stopService(COMMUTE);
            platform.advance(120);
            platform.startService(COMMUTE);
            until("14:00");
            assertTrue(commute().stream().allMatch(m -> m.state.isFinal()), at);
            assertEquals(0, trips(TripState.PLANNED) + trips(TripState.RUNNING), at);
            assertTrue(trips(TripState.COMPLETED) >= 13, at + ": " + trips(TripState.COMPLETED));
        }
    }

    @Test
    void restartUsesTheSavedSettingsAndRefusesBrokenOnes() throws Exception {
        until("07:10");
        Set<String> before = commute().stream().map(m -> m.id).collect(Collectors.toSet());
        Path f;
        try (var s = Files.walk(repo)) {
            f = s.filter(p -> p.toString().endsWith("pbv-weekday-commute.yaml")).findFirst().orElseThrow();
        }
        String text = Files.readString(f);
        Files.writeString(f, text.replaceAll("headwayMin: \\d+", "headwayMin: 0"));
        assertThrows(IllegalArgumentException.class, () -> platform.restartService(COMMUTE));
        assertEquals(before, commute().stream().map(m -> m.id).collect(Collectors.toSet()));
        assertTrue(trips(TripState.PLANNED) > 0);

        Files.writeString(f, text.replaceAll("headwayMin: \\d+", "headwayMin: 30"));
        platform.restartService(COMMUTE);
        List<Mission.Trip> left = commute().stream().flatMap(m -> m.trips.stream()).filter(t -> t.state == TripState.PLANNED).toList();
        assertFalse(left.isEmpty());
        for (int i = 1; i < left.size(); i++) assertEquals(1800, left.get(i).departure.getEpochSecond() - left.get(i - 1).departure.getEpochSecond());
        assertEquals(ServiceState.RUNNING, view(COMMUTE).state());
    }

    @Test
    void acceptedCallsAreCarriedButNewOnesAreRefused() {
        platform.reset(TUESDAY.withHour(13));
        String drt = platform.config().services().entrySet().stream().filter(e -> "drt".equals(e.getValue().get("serviceType"))).findFirst().orElseThrow().getKey();
        String id = platform.randomCall(drt);
        platform.stopService(drt);
        assertEquals(ServiceState.STOPPING, view(drt).state());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> platform.randomCall(drt)).getMessage().contains("멈춰"));
        for (int i = 0; i < 1000 && view(drt).going() > 0; i++) platform.advance(10);
        Mission m = engine.missions().stream().filter(x -> x.id.equals(id)).findFirst().orElseThrow();
        assertEquals(State.COMPLETED, m.state);
        assertEquals(ServiceState.STOPPED, view(drt).state());
        platform.startService(drt);
        platform.randomCall(drt);
    }

    @Test
    void aServiceIsLateWhileATripIsOverdue() {
        until("06:05");
        assertEquals(0, view(COMMUTE).lateMin());
        for (String a : fleet.agents().stream().map(x -> x.id()).toList()) platform.fault(a, true);
        until("06:36");
        assertEquals(6, view(COMMUTE).lateMin());
    }
}
