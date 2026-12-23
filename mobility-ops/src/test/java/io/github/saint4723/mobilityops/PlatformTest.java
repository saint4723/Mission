package io.github.saint4723.mobilityops;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;

/** 플랫폼을 예시 설정의 사본으로 띄우고 시계를 손으로 보내는 시험의 공통 부분 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
abstract class PlatformTest {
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
            r.add("spring.datasource.url", () -> db.replace("{n}", String.valueOf(Long.getLong("org.gradle.test.worker", 0L) % 3)));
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
    @Autowired FleetRegistry fleet;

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

    void until(String hhmm) {
        Instant t = PlatformService.kst(TUESDAY.with(LocalTime.parse(hhmm)));
        while (platform.now().isBefore(t)) platform.advance(60);
    }

    boolean happened(String type) {
        return events.after(0).stream().anyMatch(e -> e.type().equals(type));
    }
}
