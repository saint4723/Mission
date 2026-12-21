package io.github.saint4723.mission.core;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** 새 문서의 뼈대. 값은 저장소 예시 파일과 같은 형태로 채운다. */
public final class NewDocs {
    public static final String API_VERSION = "mission.platform/v1alpha1";
    public static final ZoneOffset KST = ZoneOffset.ofHours(9);

    private NewDocs() {}

    public static String iso(OffsetDateTime t) {
        return t.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    public static Map<String, Object> route(String id) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("apiVersion", API_VERSION);
        d.put("kind", "Route");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("version", "0.1.0");
        m.put("title", "새 노선");
        d.put("metadata", m);
        d.put("odd", "road-zone");
        d.put("shape", "round-trip");
        d.put("defaultDwellSec", 30);
        d.put("stops", new ArrayList<>());
        return d;
    }

    private static Map<String, Object> spec(String id, String role, String template, String version) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("apiVersion", API_VERSION);
        d.put("kind", "MissionSpec");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        Map<String, Object> by = new LinkedHashMap<>();
        by.put("role", role);
        m.put("requestedBy", by);
        m.put("createdAt", iso(OffsetDateTime.now(KST)));
        d.put("metadata", m);
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", template);
        t.put("version", version);
        d.put("template", t);
        d.put("params", new LinkedHashMap<>());
        d.put("priority", 5);
        return d;
    }

    public static Map<String, Object> pbvSpec(String id, String templateVersion, String routeId) {
        Map<String, Object> d = spec(id, "operator", DocKind.PBV_TEMPLATE, templateVersion);
        Map<String, Object> p = Docs.map(d, "params");
        if (routeId != null) p.put("route", routeId);
        p.put("tripCount", 12);
        p.put("vehicleCount", 3);
        OffsetDateTime tomorrow7 = OffsetDateTime.now(KST).plusDays(1).withHour(7).withMinute(0).withSecond(0).withNano(0);
        p.put("firstDepartureTime", iso(tomorrow7));
        p.put("headwayMin", 15);
        p.put("minPassengerCapacity", 8);
        p.put("minBatteryPct", 60);
        return d;
    }

    public static Map<String, Object> robotSpec(String id, String templateVersion) {
        Map<String, Object> d = spec(id, "serviceProvider", DocKind.ROBOT_TEMPLATE, templateVersion);
        Map<String, Object> p = Docs.map(d, "params");
        Map<String, Object> parcel = new LinkedHashMap<>();
        parcel.put("weightKg", 2);
        parcel.put("size", "S");
        p.put("parcel", parcel);
        p.put("deadline", iso(OffsetDateTime.now(KST).plusHours(2).truncatedTo(ChronoUnit.HOURS)));
        p.put("minBatteryPct", 30);
        p.put("oddZone", "sidewalk-zone");
        return d;
    }
}
