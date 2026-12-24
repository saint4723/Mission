package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import io.github.saint4723.mobilityops.config.ConfigLoader.Problem;
import io.github.saint4723.mobilityops.editor.EditorLink;
import io.github.saint4723.mobilityops.web.ScenarioController;
import io.github.saint4723.mobilityops.web.ScenarioController.Scenario;
import io.github.saint4723.mobilityops.web.ScenarioController.Scenarios;

/** 관제 화면의 시나리오 목록과 서비스 에디터 잇기 */
class ScenarioTest extends PlatformTest {
    static final String COMMUTE = "YAML/services/pbv-weekday-commute.yaml", TABLE = "YAML/assignments/weekday-2027-03.yaml";
    static int port;

    @DynamicPropertySource
    static void editor(DynamicPropertyRegistry r) throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        r.add("mobility.editor.url", () -> "http://localhost:" + port);
    }

    @Autowired ScenarioController controller;
    @Autowired EditorLink link;

    @BeforeEach
    void fresh() throws Exception {
        copyRepo();
        platform.reset(TUESDAY);
    }

    @AfterEach
    void clean() throws Exception {
        Files.deleteIfExists(repo.resolve("YAML/routes/broken.yaml"));
    }

    static void change(String file, String from, String to) throws Exception {
        Path f = repo.resolve(file);
        String text = Files.readString(f);
        assertTrue(text.contains(from), from);
        Files.writeString(f, text.replace(from, to));
    }

    Scenario commute() {
        return controller.scenarios().scenarios().stream().filter(s -> s.file().equals(COMMUTE)).findFirst().orElseThrow();
    }

    @Test
    void savedScenariosAreListed() {
        Scenarios s = controller.scenarios();
        assertTrue(s.running());
        assertTrue(s.valid());
        assertEquals(Set.of(), s.changed());
        assertEquals(4, s.scenarios().size());
        assertEquals(List.of(), s.problems());
        assertEquals("pbv-route", commute().type());
        assertNotNull(commute().route());
        assertTrue(commute().assigned().getFirst().agents().contains("PBV-01"));
        assertFalse(commute().changed());
    }

    @Test
    void aMistakeIsShownOnItsScenarioUntilItIsFixedAndApplied() throws Exception {
        change(COMMUTE, "route: route-demo-01", "route: no-such-route");
        Scenarios s = controller.scenarios();
        assertFalse(s.valid());
        assertEquals(Set.of(COMMUTE), s.changed());
        assertEquals(List.of(), s.problems());
        Problem p = commute().problems().getFirst();
        assertEquals(COMMUTE, p.file());
        assertTrue(p.message().contains("no-such-route"), p.message());
        assertEquals(List.of(), platform.configErrors()); // 보기만 해서는 운행이 바뀌지 않는다
        platform.reloadConfig();
        assertEquals(Set.of(COMMUTE), controller.scenarios().changed());

        change(COMMUTE, "route: no-such-route", "route: route-demo-01");
        change(COMMUTE, "headwayMin: 15", "headwayMin: 30");
        assertTrue(controller.scenarios().valid());
        assertTrue(commute().changed());
        platform.reloadConfig();
        assertEquals(Set.of(), controller.scenarios().changed());
        assertFalse(commute().changed());
    }

    @Test
    void aFileThatDoesNotFitTheSchemaStillShowsItsTitle() throws Exception {
        String title = commute().title();
        change(COMMUTE, "headwayMin: 15", "headwayMin: often");
        assertEquals(title, commute().title());
        assertFalse(commute().problems().isEmpty());
    }

    @Test
    void aWrongAssignmentBelongsToItsService() throws Exception {
        change(TABLE, "PBV-01", "PBV-99");
        Scenarios s = controller.scenarios();
        assertEquals(List.of(), s.problems());
        assertTrue(commute().problems().stream().allMatch(p -> p.file().equals(TABLE) && p.message().contains("PBV-99")), commute().problems().toString());
        assertFalse(commute().problems().isEmpty());
    }

    /** 에디터에서 차량 파일을 새로 만들어 PBV를 넣으면 번호가 다시 01부터 매겨지던 일 */
    @Test
    void vehiclesInTwoFilesAreReportedTogetherWithBothFiles() throws Exception {
        Path extra = repo.resolve("YAML/fleet/fleet-new.yaml");
        String text = Files.readString(repo.resolve("YAML/fleet/sejong-fleet.yaml"));
        Files.writeString(extra, text.replace("id: sejong-fleet", "id: fleet-new").replaceAll("(id|home): (depot|base)", "$1: other-$2").replace("id: DR-", "id: DR-9"));
        try {
            Problem p = controller.scenarios().problems().getFirst();
            assertEquals(1, controller.scenarios().problems().size());
            assertEquals("차량 id 중복: PBV-01, PBV-02, PBV-03 (YAML/fleet/fleet-new.yaml와 YAML/fleet/sejong-fleet.yaml에 모두 있음)", p.message());
        } finally {
            Files.delete(extra);
        }
    }

    @Test
    void anUnreadableFileIsShownOnItsOwn() throws Exception {
        Files.writeString(repo.resolve("YAML/routes/broken.yaml"), "kind: [Route\n");
        Scenarios s = controller.scenarios();
        assertEquals(List.of("YAML/routes/broken.yaml"), s.problems().stream().map(Problem::file).toList());
        assertEquals(4, s.scenarios().size());
    }

    @Test
    void theEditorIsFoundAndItsFolderCompared() throws Exception {
        assertNotEquals(EditorLink.State.ON, link.status().state());
        String[] folder = {repo.toString()};
        HttpServer web = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        web.createContext("/api/capabilities", x -> {
            byte[] body = ("{\"server\":\"mission-service-editor\",\"repo\":\"" + folder[0].replace("\\", "\\\\") + "\"}").getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        web.start();
        try {
            assertEquals(EditorLink.State.ON, link.status().state());
            folder[0] = repo.resolve("YAML").toString();
            assertEquals(EditorLink.State.ON, link.status().state());
            folder[0] = Files.createTempDirectory("other").toString();
            assertEquals(EditorLink.State.OTHER_FOLDER, link.status().state());
        } finally {
            web.stop(0);
        }
    }

    /** 진짜 에디터 대신 받은 설정을 적고 실패하는 실행 파일로 확인한다 */
    @Test
    void theEditorIsStartedFromHere() throws Exception {
        Path dir = Files.createDirectories(repo.resolve("scenario-editor"));
        Files.writeString(dir.resolve("gradlew.bat"), "@echo off\r\necho %1 %EDITOR_OPENBROWSER% %SERVER_PORT%>started.txt\r\nexit /b 1\r\n");
        Files.writeString(dir.resolve("gradlew"), "#!/bin/sh\necho $1 $EDITOR_OPENBROWSER $SERVER_PORT>started.txt\nexit 1\n");
        dir.resolve("gradlew").toFile().setExecutable(true);
        assertEquals(EditorLink.State.STARTING, link.start().state());
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        while (link.status().state() == EditorLink.State.STARTING && Instant.now().isBefore(until)) Thread.sleep(100);
        assertEquals(EditorLink.State.OFF, link.status().state());
        assertNotNull(link.status().problem());
        assertEquals(":server:bootRun false " + port, Files.readString(dir.resolve("started.txt")).strip());
    }
}
