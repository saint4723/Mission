package io.github.saint4723.mobilityops.editor;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import jakarta.annotation.PreDestroy;

/** 같은 컴퓨터의 서비스 에디터가 켜져 있는지, 같은 폴더를 고치는지 알아보고, 꺼져 있으면 켠다. */
@Component
public class EditorLink {
    private static final Logger log = LoggerFactory.getLogger(EditorLink.class);

    /** OTHER_FOLDER: 켜져 있지만 이 서버가 읽는 폴더가 아닌 곳을 고치고 있음 */
    public enum State { ON, OTHER_FOLDER, STARTING, OFF }

    /** folder: 에디터가 고치는 폴더. problem: 켜지 못한 이유 */
    public record Status(String url, State state, String folder, String problem) {}

    private final String url;
    private final Path root;
    private final Path startLog = Path.of(System.getProperty("java.io.tmpdir"), "mobility-ops-editor.log");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(700)).proxy(ProxySelector.of(null)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final int port; // 이 서버의 포트
    private Process process; // 이 서버가 켠 에디터

    public EditorLink(PlatformProperties props, ConfigLoader loader, @Value("${server.port:8080}") int port) {
        this.port = port;
        this.url = props.editor().url().replaceAll("/+$", "");
        this.root = loader.root();
    }

    public Status status() {
        String folder = folder();
        if (folder != null) return new Status(url, sameFolder(folder) ? State.ON : State.OTHER_FOLDER, folder, null);
        synchronized (this) {
            if (process == null) return new Status(url, State.OFF, null, null);
            if (process.isAlive()) return new Status(url, State.STARTING, null, null);
            return new Status(url, State.OFF, null, "에디터가 켜지지 않고 끝났습니다. 까닭은 " + startLog + " 파일에 있습니다");
        }
    }

    /** 에디터가 고치는 폴더. 켜져 있지 않으면 null */
    private String folder() {
        try {
            var r = http.send(HttpRequest.newBuilder(URI.create(url + "/api/capabilities")).timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) return null;
            JsonNode c = json.readTree(r.body());
            return "mission-service-editor".equals(c.path("server").asText()) ? c.path("repo").asText() : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** 에디터에서는 저장소 폴더 대신 그 안의 YAML 폴더를 골라도 같은 파일을 고친다 */
    private boolean sameFolder(String folder) {
        try {
            Path f = Path.of(folder);
            return Files.isSameFile(f, root) || Files.isDirectory(root.resolve("YAML")) && Files.isSameFile(f, root.resolve("YAML"));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** 에디터를 켠다. 다 켜질 때까지 기다리지 않는다. 처음에는 필요한 것을 내려받느라 몇 분 걸릴 수 있다. */
    public Status start() {
        Status now = status();
        if (now.state() != State.OFF) return now;
        synchronized (this) {
            if (process != null && process.isAlive()) return new Status(url, State.STARTING, null, null);
            Path dir = root.resolve("scenario-editor");
            Path gradle = dir.resolve(System.getProperty("os.name").startsWith("Windows") ? "gradlew.bat" : "gradlew");
            if (!Files.isRegularFile(gradle)) throw new IllegalArgumentException("에디터가 없습니다: " + gradle);
            ProcessBuilder b = new ProcessBuilder(gradle.toString(), ":server:bootRun", "--console=plain").directory(dir.toFile()).redirectErrorStream(true).redirectOutput(startLog.toFile());
            Map<String, String> env = b.environment();
            env.put("JAVA_HOME", System.getProperty("java.home")); // Eclipse에 든 JDK로 돌고 있으면 따로 설치한 JDK가 없을 수 있다
            env.put("EDITOR_OPENBROWSER", "false"); // 관제 화면이 고칠 곳을 바로 연다
            env.put("EDITOR_PLATFORMURL", "http://localhost:" + port); // 에디터가 시뮬레이션 화면을 열 곳
            int editorPort = URI.create(url).getPort();
            if (editorPort > 0) env.put("SERVER_PORT", String.valueOf(editorPort));
            env.remove("SERVER_ADDRESS");
            try {
                process = b.start();
            } catch (IOException e) {
                throw new IllegalArgumentException("에디터를 켜지 못했습니다: " + e.getMessage());
            }
            log.info("서비스 에디터를 켭니다. 기록: {}", startLog);
            return new Status(url, State.STARTING, null, null);
        }
    }

    /** 이 서버가 켠 에디터는 함께 끈다 */
    @PreDestroy
    synchronized void stop() {
        if (process == null) return;
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
    }
}
