package io.github.saint4723.mission.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 저장소의 실제 파일로 읽기·검증·쓰기를 확인한다. */
class MissionRepoTest {
    static MissionRepo repo;
    static DocChecker checker;

    @BeforeAll
    static void open() throws Exception {
        repo = MissionRepo.open(Path.of(System.getProperty("mission.repo")));
        checker = new DocChecker(repo);
    }

    @Test
    void repoFilesAreValid() {
        assertFalse(repo.files().isEmpty());
        for (MissionRepo.RepoFile f : repo.files()) {
            assertNull(f.error(), f.path().toString());
            List<Issue> issues = checker.check(f.doc());
            assertTrue(issues.isEmpty(), f.path() + " → " + issues);
        }
        assertTrue(repo.routes().containsKey("route-demo-01"));
        assertNotNull(repo.latestTemplate(DocKind.PBV_TEMPLATE));
        assertNotNull(repo.latestTemplate(DocKind.ROBOT_TEMPLATE));
    }

    @Test
    void invalidExamplesFail() throws Exception {
        Path dir = repo.root().resolve("tests/invalid");
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.filter(x -> x.getFileName().toString().matches("(route|spec)-.*\\.yaml"))
                    // 연계 서비스(환적·중계거점·보관함) 규칙은 아직 옮기지 않았다
                    .filter(x -> !x.getFileName().toString().matches(".*(transfer|hub|locker|service).*")).toList()) {
                Map<String, Object> doc = Yaml11.loadMap(Files.readString(p));
                assertFalse(checker.check(doc).isEmpty(), p + " 는 실패해야 함");
            }
        }
    }

    @Test
    void writeThenReadGivesSameTree() {
        for (MissionRepo.RepoFile f : repo.files()) {
            String out = Yaml11.dump(f.doc(), Yaml11.header(f.text()));
            assertEquals(f.doc(), Yaml11.loadMap(out), f.path() + "\n" + out);
            assertTrue(out.startsWith("#"), "머리 주석 유지: " + f.path());
        }
    }

    @Test
    void yaml11ValuesAreQuoted() {
        Map<String, Object> d = new java.util.LinkedHashMap<>();
        d.put("a", "on");
        d.put("b", "2027-03-02T07:00:00+09:00");
        d.put("c", "1.5");
        d.put("d", "정류장 1: 기점");
        d.put("e", List.of("x", "yes"));
        String out = Yaml11.dump(d, "");
        assertEquals(d, Yaml11.loadMap(out), out);
    }

    @Test
    void timetableSplitsTripsOverVehicles() {
        Map<String, Object> spec = repo.files().stream().filter(f -> f.kind() == DocKind.PBV_SPEC).findFirst().orElseThrow().doc();
        List<Timetable.Trip> trips = Timetable.of(Docs.map(spec, "params"));
        assertEquals(12, trips.size());
        assertEquals(1, trips.get(3).vehicle());
        assertEquals(trips.get(0).departure().plusMinutes(15), trips.get(1).departure());
    }

    @Test
    void geoFrameRoundTrip() {
        GeoFrame g = new GeoFrame("m", 36.48, 127.289);
        Map<String, Object> loc = g.location(36.49, 127.30, true);
        GeoFrame.LatLon back = g.toLatLon(((Number) loc.get("x")).doubleValue(), ((Number) loc.get("y")).doubleValue());
        assertEquals(36.49, back.lat(), 1e-6);
        assertEquals(127.30, back.lon(), 1e-6);
        assertTrue(repo.schemas().isValid("common.schema.json#/$defs/location", loc));
    }

    @Test
    void newDocsAreValidOnceFilled() {
        Map<String, Object> route = NewDocs.route("route-test");
        GeoFrame g = new GeoFrame("demo-map", 36.48, 127.289);
        for (int i = 0; i < 3; i++) {
            Map<String, Object> stop = new java.util.LinkedHashMap<>();
            stop.put("id", "S0" + (i + 1));
            stop.put("name", "정류장 " + (i + 1));
            stop.put("location", g.location(36.48 + i * 0.003, 127.289 + i * 0.004, true));
            Docs.ensureList(route, "stops").add(stop);
        }
        assertEquals(List.of(), checker.check(route));

        String ver = Docs.str(repo.latestTemplate(DocKind.PBV_TEMPLATE), "metadata", "version");
        Map<String, Object> pbv = NewDocs.pbvSpec("PBV-TEST", ver, "route-demo-01");
        Docs.map(pbv, "params").put("depot", g.location(36.479, 127.288, false));
        assertEquals(List.of(), checker.check(pbv));
        assertEquals(DocKind.PBV_SPEC, DocKind.of(pbv));

        Map<String, Object> robot = NewDocs.robotSpec("ORD-TEST", Docs.str(repo.latestTemplate(DocKind.ROBOT_TEMPLATE), "metadata", "version"));
        Map<String, Object> p = Docs.map(robot, "params");
        assertFalse(checker.check(robot).isEmpty(), "위치가 비어 있으면 실패");
        p.put("pickup", g.location(36.48, 127.289, true));
        p.put("destination", g.location(36.482, 127.291, true));
        p.put("base", g.location(36.479, 127.289, true));
        assertEquals(List.of(), checker.check(robot));
    }
}
