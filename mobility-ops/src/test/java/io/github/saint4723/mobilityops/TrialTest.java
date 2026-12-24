package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.saint4723.mobilityops.account.Accounts;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.trial.TrialWorld;

/** 시뮬레이션 화면의 운행이 서비스 관제의 운행과 섞이지 않는 것 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TrialTest extends PlatformTest {
    @Autowired TrialWorld world;
    @Autowired Accounts accounts;
    @Value("${local.server.port}") int port;
    PlatformService trial;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY);
        trial = world.get(PlatformService.class);
        trial.reset(TUESDAY);
    }

    @Test
    void whatHappensInTheTrialDoesNotTouchOperations() {
        assertNotSame(platform, trial);
        assertNotSame(engine, world.get(MissionEngine.class));
        int run = platform.run();
        long events = db.queryForObject("select count(*) from event", Long.class), missions = db.queryForObject("select count(*) from mission", Long.class);
        trial.reset(TUESDAY.withHour(13));
        String drt = trial.config().services().entrySet().stream().filter(e -> "drt".equals(e.getValue().get("serviceType"))).findFirst().orElseThrow().getKey();
        trial.randomCall(drt);
        trial.stopService("pbv-weekday-commute");
        trial.fault("PBV-01", true);
        trial.advance(600);
        assertEquals(PlatformService.kst(TUESDAY), platform.now());
        assertEquals(run, platform.run());
        assertFalse(fleet.state("PBV-01").faulted());
        assertNull(platform.stoppedAt("pbv-weekday-commute"));
        platform.advance(0);
        assertEquals(events, db.queryForObject("select count(*) from event", Long.class));
        assertEquals(missions, db.queryForObject("select count(*) from mission", Long.class));
        assertTrue(db.queryForObject("select count(*) from trial.mission", Long.class) > 0);
        platform.advance(3600);
        assertEquals(PlatformService.kst(TUESDAY.withHour(13)).plusSeconds(600), trial.now());
    }

    @Test
    void savedSettingsCanBeTriedBeforeTheyAreApplied() throws Exception {
        Path f;
        try (var s = Files.walk(repo)) {
            f = s.filter(p -> p.toString().endsWith("pbv-weekday-commute.yaml")).findFirst().orElseThrow();
        }
        Files.writeString(f, Files.readString(f).replaceAll("headwayMin: \\d+", "headwayMin: 30"));
        trial.reset(TUESDAY);
        assertEquals(14, engine.missions().iterator().next().trips.size());
        assertEquals(7, trial.missions().iterator().next().trips.size());
        assertNotEquals(platform.appliedFiles(), trial.appliedFiles());
    }

    @Test
    void theScreenUsesItsOwnAddressAndNeedsLogin() {
        TestBrowser b = new TestBrowser("127.0.0.1", port);
        assertEquals(401, b.get("/api/trial/snapshot").statusCode());
        if (accounts.find("trial-operator") == null) accounts.create("trial-operator", "password-123", Accounts.Role.OPERATOR);
        b.get("/api/session");
        b.login("trial-operator", "password-123");
        assertEquals(200, b.post("/api/trial/sim/reset", "{\"start\":\"2027-03-02T09:00\"}").statusCode());
        assertEquals(403, b.post("/api/sim/reset", "{\"start\":\"2027-03-02T09:00\"}").statusCode());
        assertEquals(PlatformService.kst(TUESDAY), platform.now());
        assertTrue(b.get("/api/trial/snapshot").body().contains("2027-03-02T00:00:"));
        assertEquals(200, b.get("/api/trial/scenarios").statusCode());
        assertEquals(List.of(), trial.configErrors());
    }
}
