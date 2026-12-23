package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;

/** 저장소의 예시 노선 서비스(pbv-weekday-commute)를 사본으로 돌려 하루 운행, 고장, 재시작을 확인한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class RouteDayTest {
    static final LocalDateTime TUESDAY = LocalDateTime.parse("2027-03-02T06:00");
    static Path repo;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        repo = Files.createTempDirectory("mission-repo");
        r.add("mobility.repo", repo::toString);
        r.add("mobility.sim.loop", () -> "false");
        String db = System.getProperty("test.db");
        if (db != null) {
            r.add("mobility.db.mode", () -> "external");
            r.add("spring.datasource.url", () -> db);
        } else {
            Path pg = Files.createTempDirectory("mobility-pg").resolve("data");
            r.add("mobility.db.dir", pg::toString);
        }
        copyRepo();
    }

    @Autowired PlatformService platform;
    @Autowired MissionEngine engine;
    @Autowired EventLog events;
    @Autowired JdbcTemplate db;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY);
        assertEquals(List.of(), platform.configErrors());
    }

    /** 사용자가 고치는 파일에 시험이 흔들리지 않게 예시 서비스에 필요한 파일만 베낀다. */
    static void copyRepo() throws Exception {
        Path src = Path.of(System.getProperty("mission.repo"));
        for (String d : List.of("spec/schema", "templates")) {
            Files.createDirectories(repo.resolve(d));
            try (Stream<Path> s = Files.list(src.resolve(d))) {
                for (Path p : s.toList()) Files.write(repo.resolve(d).resolve(p.getFileName()), Files.readAllBytes(p));
            }
        }
        Path fixtures = Path.of("src/test/resources/repo");
        try (Stream<Path> s = Files.walk(fixtures)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                Path to = repo.resolve(fixtures.relativize(p).toString());
                Files.createDirectories(to.getParent());
                Files.write(to, Files.readAllBytes(p));
            }
        }
    }

    Mission mission() {
        assertEquals(1, engine.missions().size());
        return engine.missions().iterator().next();
    }

    void until(String hhmm) {
        Instant t = PlatformService.kst(TUESDAY.with(LocalTime.parse(hhmm)));
        while (platform.now().isBefore(t)) platform.advance(60);
    }

    long count(TripState s) {
        return mission().trips.stream().filter(t -> t.state == s).count();
    }

    boolean happened(String type) {
        return events.after(0).stream().anyMatch(e -> e.type().equals(type));
    }

    @Test
    void twoVehiclesFinishTheDay() {
        assertEquals(14, mission().trips.size());
        assertEquals(State.PLANNED, mission().state);
        until("07:00");
        assertEquals(State.RUNNING, mission().state);
        until("11:00");
        assertEquals(State.COMPLETED, mission().state);
        assertEquals(14, count(TripState.COMPLETED));
        for (Mission.Trip t : mission().trips) {
            assertEquals(t.index % 2 == 0 ? mission().trips.get(0).agentId : mission().trips.get(1).agentId, t.agentId);
            assertTrue(!t.actualDeparture.isBefore(t.departure) && t.actualDeparture.isBefore(t.departure.plusSeconds(60)), "정시 출발: " + (t.index + 1) + "회차 " + t.actualDeparture);
        }
        // 차량은 차고지로 돌아왔고 상태와 이벤트가 DB에 남았다
        assertFalse(engine.busy("PBV-01") || engine.busy("PBV-02"));
        assertEquals("COMPLETED", db.queryForObject("select state from mission where id = ?", String.class, mission().id));
        assertEquals(14, db.queryForObject("select count(*) from event where run = ? and type = 'tripCompleted'", Integer.class, platform.run()));
        assertTrue(events.openAlerts().isEmpty());
    }

    @Test
    void otherVehicleTakesRemainingTripsWhenNoSubstitute() {
        until("07:10");
        String broken = mission().trips.get(2).agentId; // 07:00 회차를 운행 중
        assertEquals(TripState.RUNNING, mission().trips.get(2).state);
        platform.fault(broken, true);
        assertEquals(State.REPLANNING, mission().state);
        until("07:19");
        assertEquals(State.REPLANNING, mission().state);
        until("07:21");
        assertEquals(State.RUNNING, mission().state);
        assertEquals(TripState.INTERRUPTED, mission().trips.get(2).state);
        assertFalse(events.openAlerts().isEmpty());
        until("13:00");
        assertEquals(State.COMPLETED, mission().state);
        assertEquals(13, count(TripState.COMPLETED));
        assertTrue(mission().trips.stream().filter(t -> t.index > 3).noneMatch(t -> broken.equals(t.agentId)));
        // 맡은 회차는 출발 순서대로 운행한다
        List<Instant> dep = mission().trips.stream().filter(t -> t.index > 3).map(t -> t.actualDeparture).toList();
        assertEquals(dep.stream().sorted().toList(), dep);
        assertTrue(happened("deadlineRisk"));
    }

    @Test
    void substituteContinuesFromNextStop() throws Exception {
        // PBV-03이 비 오는 날도 다닐 수 있으면 대체 차량이 된다
        Path f = repo.resolve("YAML/fleet/sejong-fleet.yaml");
        Files.writeString(f, Files.readString(f).replace("timeOfDay: [day], weather: [clear], maxSpeedKph: 40", "timeOfDay: [day], weather: [clear, rain], maxSpeedKph: 40"));
        platform.reset(TUESDAY);
        until("07:05");
        String broken = mission().trips.get(2).agentId;
        platform.fault(broken, true);
        assertTrue(happened("reassigned"));
        assertEquals("PBV-03", mission().trips.get(2).agentId);
        until("13:00");
        assertEquals(State.COMPLETED, mission().state);
        assertEquals(14, count(TripState.COMPLETED));
        assertTrue(events.openAlerts().isEmpty());
    }

    @Test
    void faultAtAnyMomentStillEndsTheMission() {
        for (String at : List.of("06:28", "06:30", "06:46", "07:12", "08:16", "09:59", "10:01")) {
            platform.reset(TUESDAY);
            until(at);
            platform.fault("PBV-01", true);
            until("14:00");
            assertTrue(mission().state.isFinal(), at + "에 고장: " + mission().state);
            assertTrue(mission().trips.stream().noneMatch(t -> t.state == TripState.PLANNED || t.state == TripState.RUNNING), at + "에 고장: 끝나지 않은 회차");
            assertTrue(count(TripState.COMPLETED) >= 13, at + "에 고장: " + count(TripState.COMPLETED) + "회 운행");
        }
    }

    @Test
    void repairedVehicleContinues() {
        until("07:05");
        String broken = mission().trips.get(2).agentId;
        platform.fault(broken, true);
        until("07:08");
        platform.fault(broken, false);
        assertEquals(State.RUNNING, mission().state);
        until("13:00");
        assertEquals(14, count(TripState.COMPLETED));
        assertEquals(broken, mission().trips.get(2).agentId);
    }

    @Test
    void holdResumeCancel() {
        until("07:05");
        String id = mission().id;
        platform.hold(id);
        assertEquals(State.SUSPENDED, mission().state);
        long running = count(TripState.COMPLETED);
        until("07:30");
        assertEquals(running, count(TripState.COMPLETED));
        platform.resume(id);
        assertEquals(State.RUNNING, mission().state);
        platform.cancel(id);
        assertEquals(State.CANCELLED, mission().state);
        assertThrows(IllegalArgumentException.class, () -> platform.hold(id));
        until("08:30");
        assertFalse(engine.busy("PBV-01"));
    }

    @Test
    void restartContinuesTheMission() {
        until("07:20");
        List<TripState> before = mission().trips.stream().map(t -> t.state).toList();
        platform.close();
        engine.clear();
        platform.restartForTest();
        assertEquals(before, mission().trips.stream().map(t -> t.state).toList());
        until("11:00");
        assertEquals(State.COMPLETED, mission().state);
        assertEquals(14, count(TripState.COMPLETED));
    }

    @Test
    void brokenConfigKeepsThePreviousOne() throws Exception {
        Path f = repo.resolve("YAML/services/pbv-weekday-commute.yaml");
        String ok = Files.readString(f);
        Files.writeString(f, ok.replace("route: route-demo-01", "route: no-such-route"));
        platform.reloadConfig();
        assertFalse(platform.configErrors().isEmpty());
        assertEquals(14, mission().trips.size());
        // 바르게 고치면 아직 시작하지 않은 임무를 새 설정으로 다시 만든다
        Files.writeString(f, ok.replace("headwayMin: 15", "headwayMin: 30"));
        platform.reloadConfig();
        assertEquals(List.of(), platform.configErrors());
        assertEquals(7, mission().trips.size());
        // 시작한 임무는 그대로 간다
        until("07:00");
        Files.writeString(f, ok.replace("headwayMin: 15", "headwayMin: 10"));
        platform.reloadConfig();
        assertTrue(engine.missions().stream().anyMatch(m -> m.trips.size() == 7 && m.state == State.RUNNING));
    }

    @Test
    void warnsWhenVehiclesAreNotEnough() throws Exception {
        assertNull(mission().warning);
        Path f = repo.resolve("YAML/assignments/weekday-2027-03.yaml");
        Files.writeString(f, Files.readString(f).replaceFirst("agents: \\[PBV-01, PBV-02]", "agents: [PBV-01]"));
        platform.reloadConfig();
        assertTrue(mission().warning.contains("2대가 필요한데 1대만"), mission().warning);
    }

    @Test
    void eventsCannotBeChanged() {
        until("06:40");
        assertThrows(Exception.class, () -> db.update("delete from event where run = ?", platform.run()));
        assertEquals(TUESDAY.toLocalDate(), platform.now().atZone(RouteMissionPlanner.KST).toLocalDate());
    }
}
