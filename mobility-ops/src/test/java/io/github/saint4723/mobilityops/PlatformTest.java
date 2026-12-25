package io.github.saint4723.mobilityops;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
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
public abstract class PlatformTest {
    static final LocalDateTime TUESDAY = LocalDateTime.parse("2027-03-02T06:00");
    static Path repo;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        if (repo == null) repo = Files.createTempDirectory("mission-repo"); // 설정이 다른 시험도 한 폴더를 쓴다. 바꾸면 먼저 띄운 플랫폼이 옛 폴더를 본다
        r.add("mobility.repo", repo::toString);
        r.add("mobility.sim.loop", () -> "false");
        r.add("mobility.clock", () -> "virtual"); // 실제 시각 관제는 RealTimeTest가 시험한다
        String db = System.getProperty("test.db");
        if (db != null) {
            r.add("mobility.db.mode", () -> "external");
            String own = "test_" + UUID.randomUUID().toString().replace("-", "");
            try (var c = DriverManager.getConnection(db); var s = c.createStatement()) {
                s.execute("create database " + own);
            }
            r.add("spring.datasource.url", () -> db.replaceFirst("(//[^/]+/)[^?]*", "$1" + own));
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

    /** 저장소의 세종 길망. 서버처럼 YAML/ 쪽을 먼저 본다 */
    public static Path sejongRoads() {
        Path root = Path.of(System.getProperty("mission.repo")), yaml = root.resolve("YAML/road-network/sejong.json");
        return Files.exists(yaml) ? yaml : root.resolve("road-network/sejong.json");
    }

    void until(String hhmm) {
        Instant t = PlatformService.kst(TUESDAY.with(LocalTime.parse(hhmm)));
        while (platform.now().isBefore(t)) platform.advance(60);
    }

    boolean happened(String type) {
        return events.after(0).stream().anyMatch(e -> e.type().equals(type));
    }

    /** 이 차량의 장애에 현장요원을 보내 조치한다 */
    void field(String agentId, String... actions) {
        int no = engine.incidents().open().stream().filter(i -> i.agentId.equals(agentId)).findFirst().orElseThrow().no;
        platform.intervene(no, "dispatch", "김현장");
        platform.advance(2);
        for (String a : actions) platform.intervene(no, a, null);
        platform.advance(2);
    }
}
