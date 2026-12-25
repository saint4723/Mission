package io.github.saint4723.mission.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.MissionRepo;

/**
 * 서버가 읽고 쓰는 폴더. 처음에는 --editor.repo(또는 실행 폴더 위의 저장소)를 열고,
 * 화면에서 저장 폴더를 고르면 그 폴더로 바꾼 뒤 설정 폴더에 기억해 다음 실행에도 쓴다.
 * 고른 폴더가 저장소(spec/schema/ 있음)가 아니면 스키마·템플릿은 처음 저장소 것을 쓰고, YAML만 그 폴더에서 읽고 쓴다.
 */
@Component
public class MissionRepoHolder {
    private static final Logger log = LoggerFactory.getLogger(MissionRepoHolder.class);
    /** 웹 화면이 읽는 폴더 (web/src/kinds.js의 FOLDERS와 같다) */
    static final List<String> READ_FOLDERS = List.of("routes", "examples", "templates", "odd", "fleet", "services", "assignments",
            "relay-hubs", "lockers", "infra", "YAML/routes", "YAML/odd", "YAML/fleet", "YAML/services", "YAML/assignments", "YAML/relay-hubs", "YAML/lockers", "YAML/infra");
    /** 저장할 수 있는 경로. 템플릿과 스키마는 이 에디터에서 바꾸지 않는다. */
    static final Pattern SAVE_PATH = Pattern.compile("(?:YAML/(?:routes|odd|fleet|services|assignments|relay-hubs|lockers|infra)|routes|examples|odd|fleet|services|assignments|relay-hubs|lockers|infra)/[A-Za-z0-9][A-Za-z0-9._-]*\\.ya?ml");
    static final String KEY = "saveDir";

    private final MissionRepo base;
    private final Path settings;
    private volatile MissionRepo repo; // 고른 폴더가 저장소면 그 저장소, 아니면 base
    private volatile Path root; // 읽고 쓰는 폴더

    public MissionRepoHolder(EditorProperties props) {
        try {
            this.base = MissionRepo.open(locate(props.repo()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String sd = props.settingsDir();
        this.settings = (sd == null || sd.isBlank() ? Path.of(System.getProperty("user.home"), ".mission-scenario-editor") : Path.of(sd)).resolve("server.properties");
        this.repo = base;
        this.root = base.root();
        String saved = loadSetting();
        if (saved != null) {
            try {
                use(Path.of(saved));
                log.info("화면에서 고른 저장 폴더를 씁니다: {}", root);
            } catch (Exception e) {
                log.warn("기억한 저장 폴더 {}를 쓸 수 없어 {}를 엽니다: {}", saved, base.root(), e.getMessage());
            }
        }
    }

    /** 설정한 폴더, 아니면 실행 폴더에서 위로 올라가며 spec/schema/가 있는 폴더. */
    static Path locate(String configured) {
        if (configured != null && !configured.isBlank()) return Path.of(configured).toAbsolutePath().normalize();
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("spec/schema"))) return p;
        }
        throw new IllegalStateException("임무 정의 저장소 폴더를 찾지 못했습니다. --editor.repo=<Mission 폴더>로 지정하세요.");
    }

    public MissionRepo repo() {
        return repo;
    }

    /** 읽고 쓰는 폴더 */
    public Path root() {
        return root;
    }

    /** 처음 연 저장소 (--editor.repo) */
    public Path defaultRoot() {
        return base.root();
    }

    public boolean isRepo() {
        return Files.isDirectory(root.resolve("spec/schema"));
    }

    /** 저장 폴더를 바꾸고 기억한다. path가 비면 처음 저장소로 되돌린다. */
    public synchronized void switchTo(String path) throws IOException {
        if (path == null || path.isBlank()) {
            repo = base;
            root = base.root();
            saveSetting(null);
            return;
        }
        Path p = Path.of(path.trim().replaceAll("^\"|\"$", "")).toAbsolutePath().normalize();
        if (!Files.isDirectory(p)) throw new IllegalArgumentException("폴더가 없습니다: " + p);
        if (!Files.isWritable(p)) throw new IllegalArgumentException("이 폴더에 쓸 수 없습니다: " + p);
        use(p);
        saveSetting(root.equals(base.root()) ? null : root.toString());
    }

    private void use(Path p) throws IOException {
        p = p.toAbsolutePath().normalize();
        if (!Files.isDirectory(p)) throw new IOException("폴더가 없습니다: " + p);
        MissionRepo r = Files.isDirectory(p.resolve("spec/schema")) ? (p.equals(base.root()) ? base : MissionRepo.open(p)) : base;
        repo = r;
        root = p;
    }

    private String loadSetting() {
        if (!Files.isRegularFile(settings)) return null;
        Properties pr = new Properties();
        try (InputStream in = Files.newInputStream(settings)) {
            pr.load(in);
        } catch (IOException e) {
            return null;
        }
        String v = pr.getProperty(KEY);
        return v == null || v.isBlank() ? null : v;
    }

    private void saveSetting(String value) throws IOException {
        Properties pr = new Properties();
        if (Files.isRegularFile(settings)) try (InputStream in = Files.newInputStream(settings)) {
            pr.load(in);
        }
        if (value == null) pr.remove(KEY);
        else pr.setProperty(KEY, value);
        Files.createDirectories(settings.getParent());
        try (OutputStream out = Files.newOutputStream(settings)) {
            pr.store(out, "mission service editor");
        }
    }

    public record FileText(String path, String text) {}

    public List<FileText> files() throws IOException {
        Path r = root;
        List<FileText> out = new ArrayList<>();
        for (String folder : READ_FOLDERS) {
            Path dir = r.resolve(folder);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : s.filter(x -> x.getFileName().toString().matches(".*\\.ya?ml")).sorted().toList()) {
                    out.add(new FileText(folder + "/" + p.getFileName(), Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
        }
        // 저장소가 아닌 폴더면 템플릿은 처음 저장소 것을 함께 보낸다 (서비스 검증에 필요)
        if (!isRepo()) {
            Path dir = base.root().resolve("templates");
            if (Files.isDirectory(dir) && out.stream().noneMatch(f -> f.path().startsWith("templates/"))) {
                try (Stream<Path> s = Files.list(dir)) {
                    for (Path p : s.filter(x -> x.getFileName().toString().matches(".*\\.ya?ml")).sorted().toList()) {
                        out.add(new FileText("templates/" + p.getFileName(), Files.readString(p, StandardCharsets.UTF_8)));
                    }
                }
            }
        }
        return out;
    }

    public Map<String, String> schemas() throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (Stream<Path> s = Files.list(repo.root().resolve("spec/schema"))) {
            for (Path p : s.filter(x -> x.getFileName().toString().endsWith(".schema.json")).sorted().toList()) {
                out.put(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    /** 고른 폴더 안의 허용된 하위 폴더에만 쓴다. */
    public synchronized void save(String path, String text) throws IOException {
        Path target = target(path);
        if (repo.root().equals(root)) repo.save(target, text == null ? "" : text);
        else {
            Files.createDirectories(target.getParent());
            Files.writeString(target, text == null ? "" : text, StandardCharsets.UTF_8);
        }
    }

    /** 다른 파일로 합친 파일을 지운다. 화면이 읽은 뒤에 내용이 바뀌었으면(expected와 다르면) 지우지 않는다. */
    public synchronized void delete(String path, String expected) throws IOException {
        Path target = target(path);
        if (!Files.exists(target)) return;
        if (!Files.readString(target, StandardCharsets.UTF_8).equals(expected)) {
            throw new IllegalArgumentException("그 사이 파일이 바뀌어 지우지 않았습니다: " + path);
        }
        Files.delete(target);
        if (repo.root().equals(root)) repo.reload();
    }

    private Path target(String path) {
        if (path == null || !SAVE_PATH.matcher(path).matches()) {
            throw new IllegalArgumentException("저장할 수 없는 경로입니다: " + path + " (routes, examples, odd, fleet, services, assignments, relay-hubs, lockers 폴더와 YAML/ 아래 설정 폴더의 .yaml만)");
        }
        Path r = root;
        // YAML 폴더 자체를 저장 폴더로 골랐으면 앞의 YAML/을 뗀다
        if (path.startsWith("YAML/") && !isRepo() && !Files.isDirectory(r.resolve("YAML"))) path = path.substring("YAML/".length());
        Path target = r.resolve(path).normalize();
        if (!target.startsWith(r)) throw new IllegalArgumentException("저장 폴더 밖 경로입니다: " + path);
        return target;
    }
}
