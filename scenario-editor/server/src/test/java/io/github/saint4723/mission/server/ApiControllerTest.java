package io.github.saint4723.mission.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 저장소 사본을 열어 REST API를 실제 HTTP로 부른다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiControllerTest {
    static Path repo;
    static Path settings;
    static Path other;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws IOException {
        repo = Files.createTempDirectory("mission-repo");
        Path src = Path.of(System.getProperty("mission.repo"));
        for (String d : new String[] {"spec/schema", "routes", "templates", "odd", "fleet", "services", "assignments", "examples",
                "YAML/routes", "YAML/odd", "YAML/fleet", "YAML/services", "YAML/assignments"}) {
            Path from = src.resolve(d);
            if (!Files.isDirectory(from)) continue;
            Files.createDirectories(repo.resolve(d));
            try (Stream<Path> s = Files.list(from)) {
                for (Path p : s.toList()) Files.copy(p, repo.resolve(d).resolve(p.getFileName()));
            }
        }
        settings = Files.createTempDirectory("mission-settings");
        other = Files.createTempDirectory("mission-out");
        r.add("editor.repo", repo::toString);
        r.add("editor.settings-dir", settings::toString);
        r.add("editor.open-browser", () -> "false");
        r.add("server.port", () -> "0");
    }

    @AfterAll
    static void clean() throws IOException {
        for (Path d : new Path[] {repo, settings, other}) {
            try (Stream<Path> s = Files.walk(d)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Value("${local.server.port}")
    int port;

    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> send(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void capabilitiesAndFiles() throws Exception {
        var c = send("GET", "/api/capabilities", null);
        assertEquals(200, c.statusCode());
        assertTrue(c.body().contains("\"server\":\"mission-service-editor\""));
        var f = send("GET", "/api/files", null);
        assertTrue(f.body().contains("fleet/sejong-fleet.yaml"), f.body());
        var s = send("GET", "/api/schemas", null);
        assertTrue(s.body().contains("\"fleet.schema.json\":{"));
    }

    @Test
    void savesOnlyInsideAllowedFolders() throws Exception {
        var ok = send("PUT", "/api/files", "{\"path\":\"services/new-svc.yaml\",\"text\":\"# 시험\\n\"}");
        assertEquals(200, ok.statusCode(), ok.body());
        assertEquals("# 시험\n", Files.readString(repo.resolve("services/new-svc.yaml")));
        var inData = send("PUT", "/api/files", "{\"path\":\"YAML/services/new-svc.yaml\",\"text\":\"# 시험\\n\"}");
        assertEquals(200, inData.statusCode(), inData.body());
        assertEquals("# 시험\n", Files.readString(repo.resolve("YAML/services/new-svc.yaml")));
        for (String path : new String[] {"relay-hubs/new-hubs.yaml", "lockers/new-lockers.yaml", "YAML/relay-hubs/new-hubs.yaml", "YAML/lockers/new-lockers.yaml", "YAML/infra/new-infra.yaml"}) {
            var r = send("PUT", "/api/files", "{\"path\":\"" + path + "\",\"text\":\"# 시험\\n\"}");
            assertEquals(200, r.statusCode(), r.body());
            assertEquals("# 시험\n", Files.readString(repo.resolve(path)));
        }
        for (String bad : new String[] {"../evil.yaml", "templates/x.yaml", "services/../../x.yaml", "spec/schema/a.json", "YAML/templates/x.yaml", "YAML/../x.yaml"}) {
            var r = send("PUT", "/api/files", "{\"path\":\"" + bad + "\",\"text\":\"x\"}");
            assertEquals(400, r.statusCode(), bad);
        }
    }

    @Test
    void deletesOnlyUnchangedFilesInsideAllowedFolders() throws Exception {
        Path file = repo.resolve("YAML/fleet/old-fleet.yaml");
        Files.writeString(file, "# 지금\n");
        assertEquals(400, send("DELETE", "/api/files", "{\"path\":\"YAML/fleet/old-fleet.yaml\",\"text\":\"# 예전\\n\"}").statusCode());
        assertTrue(Files.exists(file));
        assertEquals(400, send("DELETE", "/api/files", "{\"path\":\"templates/pbv-fixed-route.yaml\",\"text\":\"\"}").statusCode());
        var ok = send("DELETE", "/api/files", "{\"path\":\"YAML/fleet/old-fleet.yaml\",\"text\":\"# 지금\\n\"}");
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(!Files.exists(file));
    }

    @Test
    void generateNeedsDescription() throws Exception {
        var r = send("POST", "/api/generate", "{\"description\":\"\"}");
        assertEquals(400, r.statusCode());
        assertTrue(r.body().contains("서술이 비어"));
    }

    @Test
    void switchesSaveFolderAndRemembersIt() throws Exception {
        var sw = send("POST", "/api/repo", "{\"path\":\"" + other.toString().replace("\\", "\\\\") + "\"}");
        assertEquals(200, sw.statusCode(), sw.body());
        assertTrue(sw.body().contains("\"isRepo\":false"), sw.body());
        var ok = send("PUT", "/api/files", "{\"path\":\"services/out.yaml\",\"text\":\"# 밖\\n\"}");
        assertEquals(200, ok.statusCode(), ok.body());
        assertEquals("# 밖\n", Files.readString(other.resolve("services/out.yaml")));
        var f = send("GET", "/api/files", null);
        assertTrue(f.body().contains("services/out.yaml") && f.body().contains("templates/"), f.body());
        assertTrue(send("GET", "/api/schemas", null).body().contains("fleet.schema.json"));
        assertTrue(Files.readString(settings.resolve("server.properties")).contains("saveDir"));
        assertEquals(400, send("POST", "/api/repo", "{\"path\":\"" + other.resolve("nope").toString().replace("\\", "\\\\") + "\"}").statusCode());
        var back = send("POST", "/api/repo", "{\"path\":\"\"}");
        assertTrue(back.body().contains("\"isRepo\":true"), back.body());
        assertTrue(!Files.readString(settings.resolve("server.properties")).contains("saveDir"));
    }
}
