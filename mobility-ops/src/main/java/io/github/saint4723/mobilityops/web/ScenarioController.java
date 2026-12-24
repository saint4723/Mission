package io.github.saint4723.mobilityops.web;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import io.github.saint4723.mobilityops.config.ConfigLoader.Doc;
import io.github.saint4723.mobilityops.config.ConfigLoader.Problem;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.editor.EditorLink;

/**
 * 서비스 에디터에서 만든 시나리오(서비스와 그 노선, 배정) 목록. 지금 운행하는 설정이 아니라 폴더에 저장된 파일을 그때그때 읽으므로,
 * 에디터에서 저장한 것이 운행에 반영하기 전에도 오류와 함께 보인다.
 */
@Primary // 시뮬레이션 화면의 것(trial 모듈)과 가린다
@RestController
@RequestMapping("/api")
public class ScenarioController {
    private final PlatformService platform;
    private final ConfigLoader loader;
    private final EditorLink editor;

    public ScenarioController(PlatformService platform, ConfigLoader loader, EditorLink editor) {
        this.platform = platform;
        this.loader = loader;
        this.editor = editor;
    }

    /** from, to: 배정표의 기간 */
    public record Assigned(String from, String to, Set<String> agents) {}

    /** changed: 저장했지만 아직 운행에 반영하지 않은 것이 있는지 */
    public record Scenario(String id, String title, String type, String file, List<Map<String, Object>> hours, String route, List<Assigned> assigned, boolean changed,
                           List<Problem> problems, List<Problem> notices) {}

    /** running: 지금 쓰고 있는 설정이 있는지. changed: 운행에 반영하지 않은 파일. problems, notices: 한 시나리오의 것이 아닌 오류와 안내 */
    public record Scenarios(String folder, boolean running, boolean valid, Set<String> changed, List<Scenario> scenarios, List<Problem> problems, List<Problem> notices, EditorLink.Status editor) {}

    @GetMapping("/scenarios")
    public Scenarios scenarios() {
        ConfigLoader.Result saved = loader.load();
        Map<String, String> applied = platform.read(platform::appliedFiles);
        boolean running = platform.read(() -> platform.config() != null);
        Set<String> changed = new TreeSet<>(saved.files().keySet());
        changed.addAll(applied.keySet());
        changed.removeIf(f -> Objects.equals(saved.files().get(f), applied.get(f)));

        List<Problem> problems = new ArrayList<>(saved.problems()), notices = new ArrayList<>(saved.notices());
        List<Scenario> out = new ArrayList<>();
        for (Doc d : saved.docs()) {
            if (!d.kind().equals("ServiceConfig")) continue;
            Set<String> files = new LinkedHashSet<>(List.of(d.file()));
            String route = null;
            String routeId = Docs.str(d.content(), "pbvRoute", "route");
            for (Doc r : saved.docs()) {
                if (routeId == null || !r.kind().equals("Route") || !routeId.equals(r.id())) continue;
                files.add(r.file());
                route = Docs.str(r.content(), "metadata", "title");
            }
            List<Problem> mine = saved.problems().stream().filter(p -> belongs(p, d, files)).toList();
            List<Problem> tips = saved.notices().stream().filter(p -> belongs(p, d, files)).toList();
            problems.removeAll(mine);
            notices.removeAll(tips);
            List<Assigned> assigned = new ArrayList<>();
            for (Doc a : saved.docs()) {
                if (!a.kind().equals("Assignment")) continue;
                Set<String> agents = new LinkedHashSet<>();
                Docs.maps(a.content(), "entries").stream().filter(e -> d.id() != null && d.id().equals(Docs.str(e, "service", "ref"))).forEach(e -> agents.addAll(ConfigSnapshot.strings(e.get("agents"))));
                if (agents.isEmpty()) continue;
                files.add(a.file());
                assigned.add(new Assigned(Docs.str(a.content(), "validFrom"), Docs.str(a.content(), "validTo"), agents));
            }
            String title = Docs.str(d.content(), "metadata", "title");
            out.add(new Scenario(d.id(), title != null ? title : d.file(), Docs.str(d.content(), "serviceType"), d.file(), Docs.maps(d.content(), "hours"), route, assigned,
                    files.stream().anyMatch(changed::contains), mine, tips));
        }
        return new Scenarios(loader.root().toString(), running, saved.snapshot() != null, changed, out, problems, notices, editor.status());
    }

    private static boolean belongs(Problem p, Doc service, Set<String> files) {
        return p.service() != null ? p.service().equals(service.id()) : p.file() != null && files.contains(p.file());
    }

    /** 서비스 에디터를 켠다 */
    @PostMapping(path = "/config/editor", consumes = MediaType.APPLICATION_JSON_VALUE)
    public EditorLink.Status startEditor(@RequestBody Map<String, Object> ignored) {
        return editor.start();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> bad(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }
}
