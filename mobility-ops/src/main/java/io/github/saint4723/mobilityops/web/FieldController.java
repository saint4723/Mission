package io.github.saint4723.mobilityops.web;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.InfraFault;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.TemplateExpander;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;

/** 출동한 현장요원이 자기 출동 한 건만 보는 화면의 API. 짐작할 수 없는 열쇠를 아는 사람만 쓸 수 있고, 출동이 끝나면 열리지 않는다. */
@RestController
public class FieldController {
    private static final Set<String> ACTIONS = Set.of("done", "exclude", "taken");

    private final PlatformService platform;
    private final MissionEngine engine;
    private final FleetRegistry fleet;

    public FieldController(PlatformService platform, MissionEngine engine, FleetRegistry fleet) {
        this.platform = platform;
        this.engine = engine;
        this.fleet = fleet;
    }

    /** todo: 현장에서 할 일. code: 새 로봇에 화물을 옮겨 실을 때 쓸 코드. infra: 차량이 아니라 이동형 인프라인지 */
    public record Field(String worker, String agentId, String what, String errorCode, String diagnosis, double[] at, List<String> todo, String code, boolean collecting, boolean reported, boolean infra) {}

    @GetMapping("/api/field/{token}")
    public ResponseEntity<Field> field(@PathVariable String token) {
        Field f = platform.read(() -> {
            Incident i = engine.incidents().byWorker(token);
            InfraFault u = i == null ? platform.infraWork(token) : null;
            return i != null ? view(i) : u != null ? view(u) : null;
        });
        return f == null ? ResponseEntity.notFound().build() : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(f);
    }

    public record Report(String report) {}

    @PostMapping(path = "/api/field/{token}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> act(@PathVariable String token, @PathVariable String action, @RequestBody Report q) {
        Integer no = platform.read(() -> {
            Incident i = engine.incidents().byWorker(token);
            return i == null ? null : i.no;
        });
        Integer unit = no != null ? null : platform.read(() -> {
            InfraFault f = platform.infraWork(token);
            return f == null ? null : f.no;
        });
        if (no == null && unit == null || !ACTIONS.contains(action)) return ResponseEntity.notFound().build();
        try {
            if (no != null) platform.intervene(no, action, q.report());
            else platform.interveneInfra(unit, action, q.report());
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private Field view(InfraFault f) {
        Map<String, Object> at = Docs.map(platform.config().infra().get(f.infraId), "location");
        GeoFrame.LatLon p = ConfigSnapshot.FRAME.toLatLon(((Number) at.get("x")).doubleValue(), ((Number) at.get("y")).doubleValue());
        return new Field(f.worker, f.name, "이동형 인프라 장애 (" + f.code + ")", f.code, f.log, new double[] {p.lat(), p.lon()}, List.of("장치의 현장 조작부로 조치하고 결과를 알려 주세요"), null, false, f.workDoneAt != null, true);
    }

    private Field view(Incident i) {
        VehicleState v = fleet.state(i.agentId);
        GeoFrame.LatLon p = v == null ? null : ConfigSnapshot.FRAME.toLatLon(v.x(), v.y());
        List<Mission> moving = i.transferring == null ? List.of() : platform.missions().stream().filter(x -> !x.state.isFinal() && x.delivery != null && i.agentId.equals(x.delivery.transferFrom)).toList();
        List<Mission> coded = moving.stream().filter(x -> x.contacts.containsKey(TemplateExpander.TRANSFER)).toList();
        String code = coded.isEmpty() ? null : coded.size() == 1 ? coded.getFirst().contacts.get(TemplateExpander.TRANSFER).code
                : String.join(", ", coded.stream().map(x -> x.title + " " + x.contacts.get(TemplateExpander.TRANSFER).code).toList());
        List<String> todo = i.collecting != null ? List.of("화물을 꺼내 회수해 주세요") : !moving.isEmpty() ? List.of("화물을 꺼내, 대신 오는 " + (moving.getFirst().delivery.pbv ? "PBV" : "로봇") + "에 옮겨 실어 주세요") : List.of("차량을 살펴 조치하고 결과를 알려 주세요");
        return new Field(i.worker, i.agentId, i.what, i.code, i.diagnosis, p == null ? null : new double[] {p.lat(), p.lon()}, todo, code, i.collecting != null, i.workDoneAt != null, false);
    }
}
