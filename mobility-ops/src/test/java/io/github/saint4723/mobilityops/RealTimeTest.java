package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;

import io.github.saint4723.mobilityops.PlatformService.Connection;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.trial.TrialWorld;
import io.github.saint4723.mobilityops.web.ApiController;
import io.github.saint4723.mobilityops.web.ApiController.ServiceState;
import io.github.saint4723.mobilityops.web.ApiController.ServiceView;

/** 실제 시각으로 도는 서비스 관제. 시험마다 며칠 뒤의 평일을 쓴다. */
@TestPropertySource(properties = "mobility.virtual-vehicles=PBV-01,PBV-02,DR-01")
class RealTimeTest extends PlatformTest {
    static final String COMMUTE = "pbv-weekday-commute";
    static LocalDateTime day = TUESDAY;
    static Instant real = PlatformService.kst(TUESDAY);

    @TestBean TimeMode timeMode;
    @Autowired ApiController api;
    @Autowired TrialWorld world;

    static TimeMode timeMode() {
        return new TimeMode(true, () -> real);
    }

    @BeforeEach
    void anotherDay() throws Exception {
        copyRepo();
        do day = day.plusDays(3); while (day.getDayOfWeek().getValue() > 5);
        real = at("06:00");
        platform.restartForTest();
        assertEquals(List.of(), platform.configErrors());
        events.openAlerts().forEach(e -> platform.ack(e.seq()));
    }

    static Instant at(String hhmm) {
        return PlatformService.kst(day.with(LocalTime.parse(hhmm)));
    }

    void go(String hhmm) {
        while (real.isBefore(at(hhmm))) {
            real = real.plusSeconds(30);
            platform.follow();
        }
        assertEquals(real, platform.now());
    }

    ServiceView view(String id) {
        return ((List<?>) api.snapshot(0).get("services")).stream().map(ServiceView.class::cast).filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    List<Mission.Trip> trips() {
        return engine.missions().stream().filter(m -> m.serviceId.equals(COMMUTE)).flatMap(m -> m.trips.stream()).toList();
    }

    boolean alerted(String type) {
        return events.openAlerts().stream().anyMatch(e -> e.type().equals(type));
    }

    String drt() {
        return platform.config().services().entrySet().stream().filter(e -> "drt".equals(e.getValue().get("serviceType"))).findFirst().orElseThrow().getKey();
    }

    @Test
    void onlyStartedServicesRunAndARestartStopsThemAgain() {
        assertTrue(platform.config().services().keySet().stream().allMatch(id -> view(id).state() == ServiceState.STOPPED));
        go("06:20");
        assertEquals(List.of(), List.copyOf(engine.missions()));
        platform.startService(COMMUTE);
        go("07:10");
        assertEquals(ServiceState.RUNNING, view(COMMUTE).state());
        assertEquals(0, view(COMMUTE).lateMin());
        long departed = trips().stream().filter(t -> t.state != TripState.PLANNED).count();
        assertTrue(departed > 0);

        platform.restartForTest();
        assertTrue(alerted("servicesStopped"));
        assertEquals(ServiceState.STOPPING, view(COMMUTE).state());
        go("09:00");
        assertEquals(departed, trips().stream().filter(t -> t.state == TripState.COMPLETED).count(), "떠난 회차만 마친다");
        assertEquals(ServiceState.STOPPED, view(COMMUTE).state());
        platform.startService(COMMUTE);
        go("09:20");
        assertTrue(trips().stream().anyMatch(t -> t.departure.isAfter(at("09:00")) && t.actualDeparture != null));
        platform.reloadConfig();
        assertEquals(ServiceState.STOPPED, view(drt()).state());
    }

    @Test
    void tripsMissedWhileTheComputerSleptAreNotSentLate() {
        platform.startService(COMMUTE);
        go("07:10");
        real = at("08:20");
        platform.follow();
        assertEquals(real, platform.now());
        assertTrue(alerted("clockSkipped"));
        go("09:40");
        assertTrue(trips().stream().filter(t -> t.departure.isAfter(at("07:10")) && t.departure.isBefore(at("08:20"))).allMatch(t -> t.actualDeparture == null));
        List<Mission.Trip> after = trips().stream().filter(t -> t.actualDeparture != null && t.departure.isAfter(at("08:20"))).toList();
        assertFalse(after.isEmpty());
        assertEquals(after.size(), after.stream().map(t -> t.departure).distinct().count());
        assertTrue(after.getLast().actualDeparture.isBefore(after.getLast().departure.plusSeconds(180)));
    }

    @Test
    void whatOnlyASimulationMayDoIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> platform.clock(30.0, null));
        assertThrows(IllegalArgumentException.class, () -> platform.reset(TUESDAY));
        assertThrows(IllegalArgumentException.class, () -> platform.fault("PBV-01", true));
        assertThrows(IllegalArgumentException.class, () -> platform.randomOrder("robot-naseong"));
        PlatformService trial = world.get(PlatformService.class);
        trial.reset(TUESDAY);
        trial.clock(30.0, false);
        trial.fault("PBV-01", true);
        assertEquals(Connection.VIRTUAL, trial.connection("DR-02"));
        assertEquals(real, platform.now());
    }

    @Test
    void vehiclesWithoutALinkAreShownAsDisconnected() {
        assertEquals(Connection.VIRTUAL, platform.connection("DR-01"));
        assertEquals(Connection.DISCONNECTED, platform.connection("DR-02"));
        ApiController.Vehicle v = ((List<?>) api.snapshot(0).get("vehicles")).stream().map(ApiController.Vehicle.class::cast).filter(x -> x.id().equals("DR-02")).findFirst().orElseThrow();
        assertNull(v.at());
        platform.startService("robot-naseong");
        go("10:01"); // DR-01은 가상으로 연결되어 있어 요청을 받을 수 있다
        assertEquals(ServiceState.RUNNING, view("robot-naseong").state());
        fleet.onState(new VehicleState("DR-02", 0, 0, 0, 80, VehicleState.Mode.IDLE, false, null, 0, null, platform.now(), null));
        assertEquals(Connection.REAL, platform.connection("DR-02"));
        go("10:02");
        assertEquals(Connection.DISCONNECTED, platform.connection("DR-02"));
    }

    @Test
    void anOperationInVirtualTimeIsNotContinued() {
        platform.startService(COMMUTE);
        go("07:10");
        int run = platform.run();
        db.update("update platform_clock set real_time = false, now_at = '2027-03-02T07:10+09'");
        platform.restartForTest();
        assertEquals(run + 1, platform.run());
        assertEquals(real, platform.now());
        assertEquals(List.of(), List.copyOf(engine.missions()));
        assertFalse(alerted("servicesStopped"));
        assertEquals(fleet.agent("PBV-01").homeX(), fleet.state("PBV-01").x());
        assertTrue(db.queryForObject("select count(*) from mission where run = ?", Integer.class, run) > 0, "지난 기록은 남는다");
    }

    @Test
    void requestsPastTheirTimeAreCancelledAndOldOnesLeaveTheScreen() {
        go("06:01");
        real = at("13:00");
        platform.follow();
        String drt = drt();
        platform.startService(drt);
        PlatformService trial = world.get(PlatformService.class); // 받아 줄 만한 출발지와 목적지를 시뮬레이션에서 빌린다
        trial.reset(day.withHour(13));
        String sample = trial.randomCall(drt);
        Mission.Call c = trial.missions().stream().filter(m -> m.id.equals(sample)).findFirst().orElseThrow().call;
        String id = platform.call(new CallPlanner.Request(drt, new DeliveryPlanner.Point(c.pickupX, c.pickupY), new DeliveryPlanner.Point(c.destX, c.destY), 1, day.withHour(15), false));
        real = at("15:00").plus(Duration.ofHours(1));
        platform.restartForTest();
        assertEquals(Mission.State.CANCELLED, engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow().state);
        assertTrue(alerted("requestExpired"));
        real = real.plus(Duration.ofDays(2));
        platform.follow();
        assertFalse(engine.has(id));
        assertEquals(1, db.queryForObject("select count(*) from mission where id = ?", Integer.class, id));
    }
}
