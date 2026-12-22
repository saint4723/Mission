package io.github.saint4723.mission.server;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.MissionRepo;

/** 서버가 연 저장소 폴더. 웹 화면에 보낼 파일 목록과 저장을 맡는다. */
@Component
public class MissionRepoHolder {
    /** 웹 화면이 읽는 폴더 (web/src/kinds.js의 FOLDERS와 같다) */
    static final List<String> READ_FOLDERS = List.of("routes", "examples", "templates", "odd", "fleet", "services", "assignments",
            "transfer-points", "relay-hubs", "lockers");
    /** 저장할 수 있는 경로. 템플릿과 스키마는 이 에디터에서 바꾸지 않는다. */
    static final Pattern SAVE_PATH = Pattern.compile("(routes|examples|odd|fleet|services|assignments)/[A-Za-z0-9][A-Za-z0-9._-]*\\.ya?ml");

    private final MissionRepo repo;

    public MissionRepoHolder(EditorProperties props) {
        Path root = locate(props.repo());
        try {
            this.repo = MissionRepo.open(root);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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

    public Path root() {
        return repo.root();
    }

    public record FileText(String path, String text) {}

    public List<FileText> files() throws IOException {
        List<FileText> out = new ArrayList<>();
        for (String folder : READ_FOLDERS) {
            Path dir = root().resolve(folder);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : s.filter(x -> x.getFileName().toString().matches(".*\\.ya?ml")).sorted().toList()) {
                    out.add(new FileText(folder + "/" + p.getFileName(), Files.readString(p, StandardCharsets.UTF_8)));
                }
            }
        }
        return out;
    }

    public Map<String, String> schemas() throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (Stream<Path> s = Files.list(root().resolve("spec/schema"))) {
            for (Path p : s.filter(x -> x.getFileName().toString().endsWith(".schema.json")).sorted().toList()) {
                out.put(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    /** 저장소 안의 허용된 폴더에만 쓴다. */
    public synchronized void save(String path, String text) throws IOException {
        if (path == null || !SAVE_PATH.matcher(path).matches()) {
            throw new IllegalArgumentException("저장할 수 없는 경로입니다: " + path + " (routes, examples, odd, fleet, services, assignments 폴더의 .yaml만)");
        }
        Path target = root().resolve(path).normalize();
        if (!target.startsWith(root())) throw new IllegalArgumentException("저장소 밖 경로입니다: " + path);
        repo.save(target, text == null ? "" : text);
    }
}
