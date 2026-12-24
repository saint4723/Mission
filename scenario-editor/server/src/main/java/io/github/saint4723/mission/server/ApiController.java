package io.github.saint4723.mission.server;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mission.ai.DraftConverter;
import io.github.saint4723.mission.ai.ScenarioDraft;
import io.github.saint4723.mission.ai.ScenarioGenerator;
import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.MissionRepo;
import io.github.saint4723.mission.core.Yaml11;

/** 웹 화면이 부르는 REST API. 웹 화면은 GET /api/capabilities로 서버가 있는지 알아낸다. */
@RestController
@RequestMapping("/api")
public class ApiController {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final MissionRepoHolder holder;
    private final EditorProperties props;

    public ApiController(MissionRepoHolder holder, EditorProperties props) {
        this.holder = holder;
        this.props = props;
    }

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("server", "mission-service-editor");
        c.put("repo", holder.root().toString());
        c.put("repoName", String.valueOf(holder.root().getFileName()));
        c.put("defaultRepo", holder.defaultRoot().toString());
        c.put("isRepo", holder.isRepo());
        if (props.platformUrl() != null && !props.platformUrl().isBlank()) c.put("platformUrl", props.platformUrl().replaceAll("/+$", ""));
        c.put("canBrowse", FolderChooser.available());
        c.put("canSave", true);
        c.put("canGenerate", true);
        c.put("model", ScenarioGenerator.MODEL);
        return c;
    }

    @GetMapping("/files")
    public Map<String, Object> files() throws IOException {
        return Map.of("files", holder.files());
    }

    @GetMapping("/schemas")
    public ResponseEntity<String> schemas() throws IOException {
        // 스키마 파일 내용(JSON)을 그대로 이어 붙여 보낸다
        StringBuilder sb = new StringBuilder("{\"schemas\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : holder.schemas().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(e.getKey()).append("\":").append(e.getValue());
        }
        sb.append("}}");
        return ResponseEntity.ok().header("Content-Type", "application/json; charset=utf-8").body(sb.toString());
    }

    public record SaveRequest(String path, String text) {}

    @PutMapping("/files")
    public Map<String, Object> save(@RequestBody SaveRequest req) throws IOException {
        holder.save(req.path(), req.text());
        return Map.of("saved", req.path());
    }

    /** 다른 파일로 합친 파일을 지운다. text는 화면이 읽었던 내용이다. */
    @DeleteMapping("/files")
    public Map<String, Object> delete(@RequestBody SaveRequest req) throws IOException {
        holder.delete(req.path(), req.text());
        return Map.of("deleted", req.path());
    }

    public record RepoRequest(String path) {}

    /** 저장 폴더를 바꾼다 (비우면 처음 저장소로). 고른 폴더는 다음 실행에도 쓴다. */
    @PostMapping("/repo")
    public Map<String, Object> switchRepo(@RequestBody RepoRequest req) throws IOException {
        holder.switchTo(req.path());
        return capabilities();
    }

    /** 이 컴퓨터에 폴더 선택 창을 띄운다 (서버가 화면이 있는 컴퓨터에서 돌 때만). 고른 경로만 돌려주고 바꾸지는 않는다. */
    @PostMapping("/repo/browse")
    public Map<String, Object> browse() {
        if (!FolderChooser.available()) throw new IllegalArgumentException("이 서버에서는 폴더 선택 창을 띄울 수 없습니다. 경로를 직접 입력하세요.");
        String picked = FolderChooser.choose(holder.root());
        return picked == null ? Map.of("cancelled", true) : Map.of("path", picked);
    }

    public record GenerateRequest(String description, String mapId, Double originLat, Double originLon) {}

    /** 서술 → PBV 노선과 운행 계획 초안. 파일은 저장하지 않고 텍스트로 돌려준다. */
    @PostMapping("/generate")
    public Map<String, Object> generate(@RequestBody GenerateRequest req) throws ScenarioGenerator.GenerationException {
        if (req.description() == null || req.description().isBlank()) throw new IllegalArgumentException("서술이 비어 있습니다.");
        MissionRepo repo = holder.repo();
        String mapId = req.mapId() == null || req.mapId().isBlank() ? "demo-map" : req.mapId();
        double lat = req.originLat() == null ? 36.4801 : req.originLat();
        double lon = req.originLon() == null ? 127.289 : req.originLon();
        List<String> routes = new ArrayList<>();
        repo.routes().forEach((id, r) -> routes.add(id + ": " + Docs.str(r, "metadata", "title") + " (정류장 " + MissionRepo.stops(r).size() + "개)"));
        var request = new ScenarioGenerator.Request(req.description(), LocalDate.now(KST).toString(), mapId, lat, lon,
                repo.inputsOf(DocKind.PBV_TEMPLATE), Map.of(), routes, null);
        ScenarioDraft draft;
        try (ScenarioGenerator gen = new ScenarioGenerator(props.anthropicApiKey())) {
            draft = gen.generate(request);
        }
        if (draft.pbv().isEmpty()) {
            throw new IllegalArgumentException("PBV 노선 운행으로 만들 수 없는 서술입니다. " + (draft.summary() == null ? "" : draft.summary()));
        }
        List<Map<String, String>> files = new ArrayList<>();
        for (DraftConverter.Generated g : DraftConverter.convert(draft, repo, new GeoFrame(mapId, lat, lon))) {
            String path = holder.root().relativize(repo.suggestPath(DocKind.of(g.doc()), g.doc())).toString().replace('\\', '/');
            files.add(Map.of("path", path, "text", Yaml11.dump(g.doc(), g.header())));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", draft.summary());
        out.put("assumptions", draft.assumptions() == null ? List.of() : draft.assumptions());
        out.put("files", files);
        return out;
    }

    public record ErrorBody(String message) {}

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorBody> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new ErrorBody(e.getMessage()));
    }

    @ExceptionHandler(ScenarioGenerator.GenerationException.class)
    public ResponseEntity<ErrorBody> generation(ScenarioGenerator.GenerationException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorBody(e.getMessage()));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<ErrorBody> io(IOException e) {
        return ResponseEntity.internalServerError().body(new ErrorBody("파일 오류: " + e.getMessage()));
    }
}
