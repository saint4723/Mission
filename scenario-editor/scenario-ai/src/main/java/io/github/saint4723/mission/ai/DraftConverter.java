package io.github.saint4723.mission.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.MissionRepo;
import io.github.saint4723.mission.core.NewDocs;

/** Claude가 만든 초안을 임무 정의 파일(노선, 임무 명세) 트리로 바꾼다. */
public final class DraftConverter {
    /** 만들어진 문서 하나와 머리 주석. */
    public record Generated(Map<String, Object> doc, String header) {}

    private DraftConverter() {}

    public static List<Generated> convert(ScenarioDraft d, MissionRepo repo, GeoFrame frame) {
        List<Generated> out = new ArrayList<>();
        String head = "# " + oneLine(d.summary()) + "\n# 서술로 만든 초안 (시나리오 에디터). 좌표와 값을 확인한 뒤 저장한다.\n";
        if ("pbv-route".equals(d.scenarioType()) || d.pbv().isPresent()) {
            d.route().ifPresent(r -> out.add(new Generated(route(r, frame), head)));
            d.pbv().ifPresent(p -> out.add(new Generated(pbv(p, repo, frame), head)));
        } else {
            d.robot().ifPresent(r -> out.add(new Generated(robot(r, repo, frame), head)));
        }
        return out;
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    static Map<String, Object> route(ScenarioDraft.RouteDraft r, GeoFrame g) {
        Map<String, Object> doc = NewDocs.route(r.id());
        Map<String, Object> meta = Docs.map(doc, "metadata");
        meta.put("title", r.title());
        Docs.put(meta, "description", r.description());
        Docs.put(doc, "odd", r.odd());
        Docs.put(doc, "shape", r.shape());
        doc.put("defaultDwellSec", Math.max(0, r.defaultDwellSec()));
        List<Object> stops = Docs.ensureList(doc, "stops");
        for (ScenarioDraft.StopDraft s : r.stops()) {
            Map<String, Object> stop = new LinkedHashMap<>();
            stop.put("id", s.id());
            stop.put("name", s.name());
            stop.put("location", g.location(s.lat(), s.lon(), true));
            s.dwellSec().ifPresent(v -> stop.put("dwellSec", Math.max(0, v)));
            if (s.via() != null && !s.via().isEmpty()) {
                List<Object> via = new ArrayList<>();
                for (ScenarioDraft.Place p : s.via()) via.add(g.location(p.lat(), p.lon(), true));
                stop.put("via", via);
            }
            stops.add(stop);
        }
        return doc;
    }

    static Map<String, Object> pbv(ScenarioDraft.PbvDraft p, MissionRepo repo, GeoFrame g) {
        Map<String, Object> tpl = repo.latestTemplate(DocKind.PBV_TEMPLATE);
        String ver = tpl == null ? "0.1.0" : Docs.str(tpl, "metadata", "version");
        Map<String, Object> doc = NewDocs.pbvSpec(p.missionId(), ver, p.routeId());
        Map<String, Object> params = Docs.map(doc, "params");
        params.put("tripCount", p.tripCount());
        params.put("vehicleCount", p.vehicleCount());
        params.put("firstDepartureTime", p.firstDepartureTime());
        params.put("headwayMin", whole(p.headwayMin()));
        params.put("depot", g.location(p.depot().lat(), p.depot().lon(), true));
        params.put("minPassengerCapacity", p.minPassengerCapacity());
        params.put("minBatteryPct", p.minBatteryPct());
        doc.put("priority", clampPriority(p.priority()));
        return doc;
    }

    static Map<String, Object> robot(ScenarioDraft.RobotDraft r, MissionRepo repo, GeoFrame g) {
        Map<String, Object> tpl = repo.latestTemplate(DocKind.ROBOT_TEMPLATE);
        String ver = tpl == null ? "0.1.0" : Docs.str(tpl, "metadata", "version");
        Map<String, Object> doc = NewDocs.robotSpec(r.missionId(), ver);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pickup", g.location(r.pickup().lat(), r.pickup().lon(), true));
        params.put("destination", g.location(r.destination().lat(), r.destination().lon(), true));
        Map<String, Object> parcel = new LinkedHashMap<>();
        parcel.put("weightKg", whole(r.parcelWeightKg()));
        parcel.put("size", r.parcelSize());
        if (r.fragile()) parcel.put("fragile", true);
        if (r.temperature() != null && !r.temperature().isBlank() && !"ambient".equals(r.temperature())) {
            parcel.put("temperature", r.temperature());
        }
        params.put("parcel", parcel);
        params.put("deadline", r.deadline());
        params.put("base", g.location(r.base().lat(), r.base().lon(), true));
        if (r.handoverMethod() != null && !r.handoverMethod().isBlank()) params.put("handoverMethod", r.handoverMethod());
        if (r.handoverWaitMin() > 0) params.put("handoverWaitMin", r.handoverWaitMin());
        params.put("minBatteryPct", r.minBatteryPct());
        params.put("oddZone", r.oddZone());
        doc.put("params", params);
        doc.put("priority", clampPriority(r.priority()));
        doc.put("deadline", r.deadline());
        return doc;
    }

    private static Object whole(double v) {
        return v == Math.rint(v) ? (Object) (int) v : (Object) v;
    }

    private static int clampPriority(int p) {
        return Math.max(1, Math.min(9, p == 0 ? 5 : p));
    }
}
