package io.github.saint4723.mission.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * 임무 정의 저장소 폴더(saint4723/Mission)의 파일 목록과 참조 대상(템플릿, 노선).
 * 스키마는 spec/schema/에서 읽으므로 저장소의 문법이 바뀌어도 에디터를 다시 빌드할 필요가 없다.
 */
public final class MissionRepo {
    public static final List<String> FOLDERS = List.of("routes", "examples", "templates", "odd", "fleet", "services", "assignments");
    /** 설정 파일 폴더. 저장소 최상위와 YAML/ 아래 두 곳에서 모두 읽는다. */
    public static final List<String> CONFIG_FOLDERS = List.of("routes", "odd", "fleet", "services", "assignments");
    public static final String DATA_DIR = "YAML";

    /** 저장소 안의 YAML 파일 하나. 읽지 못한 파일은 doc이 null이고 error에 이유가 있다. */
    public record RepoFile(Path path, String text, Map<String, Object> doc, String error) {
        public DocKind kind() {
            return doc == null ? DocKind.OTHER : DocKind.of(doc);
        }
    }

    private final Path root;
    private final List<RepoFile> files = new ArrayList<>();
    private final Map<String, Map<String, Object>> templates = new TreeMap<>();
    private final Map<String, Map<String, Object>> routes = new TreeMap<>();
    private SchemaValidator schemas;

    private MissionRepo(Path root) {
        this.root = root;
    }

    /** 폴더를 저장소로 연다. spec/schema/가 없으면 저장소가 아니라고 본다. */
    public static MissionRepo open(Path root) throws IOException {
        if (!Files.isDirectory(root.resolve("spec/schema"))) {
            throw new IOException("임무 정의 저장소가 아닙니다 (spec/schema/ 없음): " + root);
        }
        MissionRepo r = new MissionRepo(root.toAbsolutePath().normalize());
        r.reload();
        return r;
    }

    public void reload() throws IOException {
        files.clear();
        templates.clear();
        routes.clear();
        schemas = SchemaValidator.load(root.resolve("spec/schema"));
        List<String> dirs = new ArrayList<>(FOLDERS);
        for (String c : CONFIG_FOLDERS) dirs.add(DATA_DIR + "/" + c);
        for (String folder : dirs) {
            Path dir = root.resolve(folder);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.list(dir)) {
                for (Path p : s.filter(x -> x.toString().endsWith(".yaml") || x.toString().endsWith(".yml")).sorted().toList()) {
                    files.add(read(p));
                }
            }
        }
        for (RepoFile f : files) {
            if (f.doc() == null) continue;
            if (f.kind() == DocKind.TEMPLATE) templates.put(templateKey(f.doc()), f.doc());
            if (f.kind() == DocKind.ROUTE) routes.put(Docs.str(f.doc(), "metadata", "id"), f.doc());
        }
    }

    private static RepoFile read(Path p) throws IOException {
        String text = Files.readString(p, StandardCharsets.UTF_8);
        try {
            return new RepoFile(p, text, Yaml11.loadMap(text), null);
        } catch (RuntimeException e) {
            return new RepoFile(p, text, null, "YAML 오류: " + e.getMessage());
        }
    }

    static String templateKey(Map<String, Object> tpl) {
        return Docs.str(tpl, "metadata", "name") + "@" + Docs.str(tpl, "metadata", "version");
    }

    public Path root() {
        return root;
    }

    public List<RepoFile> files() {
        return List.copyOf(files);
    }

    public SchemaValidator schemas() {
        return schemas;
    }

    /** "이름@버전" → 템플릿 */
    public Map<String, Map<String, Object>> templates() {
        return templates;
    }

    /** 노선 id → 노선 */
    public Map<String, Map<String, Object>> routes() {
        return routes;
    }

    /** 이름이 같은 템플릿 가운데 가장 높은 버전. 없으면 null. */
    public Map<String, Object> latestTemplate(String name) {
        Map<String, Object> best = null;
        int[] bestV = null;
        for (Map<String, Object> t : templates.values()) {
            if (!name.equals(Docs.str(t, "metadata", "name"))) continue;
            int[] v = semver(Docs.str(t, "metadata", "version"));
            if (best == null || compare(v, bestV) > 0) {
                best = t;
                bestV = v;
            }
        }
        return best;
    }

    public List<String> templateVersions(String name) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> t : templates.values()) {
            if (name.equals(Docs.str(t, "metadata", "name"))) out.add(Docs.str(t, "metadata", "version"));
        }
        out.sort((a, b) -> compare(semver(a), semver(b)));
        return out;
    }

    static int[] semver(String s) {
        String[] p = (s == null ? "0" : s).split("\\.");
        int[] v = new int[3];
        for (int i = 0; i < 3 && i < p.length; i++) {
            try {
                v[i] = Integer.parseInt(p[i]);
            } catch (NumberFormatException e) {
                v[i] = 0;
            }
        }
        return v;
    }

    private static int compare(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        return 0;
    }

    /** 문서를 파일로 저장하고 참조 목록을 다시 읽는다. */
    public void save(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
        reload();
    }

    /** 문서 종류와 id로 저장소 안의 기본 저장 위치를 정한다. */
    public Path suggestPath(DocKind kind, Map<String, Object> doc) {
        String id = switch (kind) {
            case ROUTE -> Docs.str(doc, "metadata", "id");
            case PBV_SPEC, ROBOT_SPEC -> {
                String tpl = Docs.str(doc, "template", "name");
                String mid = Docs.str(doc, "metadata", "id");
                yield (tpl == null ? "order" : tpl) + "." + (mid == null ? "new" : mid);
            }
            case TEMPLATE -> Docs.str(doc, "metadata", "name");
            case ODD, FLEET, SERVICE, ASSIGNMENT -> Docs.str(doc, "metadata", "id");
            default -> "new";
        };
        String folder = kind.folder.isEmpty() ? "examples" : kind.folder;
        // YAML/ 폴더가 있으면 새 설정 파일은 그 아래에 둔다
        if (CONFIG_FOLDERS.contains(folder) && Files.isDirectory(root.resolve(DATA_DIR))) folder = DATA_DIR + "/" + folder;
        String safe = (id == null || id.isBlank() ? "new" : id).replaceAll("[^A-Za-z0-9._-]", "_");
        return root.resolve(folder).resolve(safe + ".yaml");
    }

    /** 노선의 정류장 (왕편). */
    public static List<Map<String, Object>> stops(Map<String, Object> route) {
        return Docs.maps(route, "stops");
    }

    public Map<String, Object> templateFor(Map<String, Object> spec) {
        return templates.get(Docs.str(spec, "template", "name") + "@" + Docs.str(spec, "template", "version"));
    }

    /** 생성 도구에 넘길 요약: 템플릿 입력 정의. */
    public Map<String, Object> inputsOf(String templateName) {
        Map<String, Object> t = latestTemplate(templateName);
        return t == null ? Map.of() : new LinkedHashMap<>(Docs.map(t, "inputs"));
    }
}
