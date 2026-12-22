package io.github.saint4723.mission.core;

import java.util.Map;

/** 에디터가 다루는 문서 종류. 임무 명세(MissionSpec)는 템플릿 이름으로 PBV 운행과 배송로봇 배송을 나눈다. */
public enum DocKind {
    ROUTE("노선", "routes"),
    PBV_SPEC("PBV 운행", "examples"),
    ROBOT_SPEC("배송로봇 배송", "examples"),
    TEMPLATE("임무 템플릿", "templates"),
    ODD("ODD 구역", "odd"),
    FLEET("차량 등록", "fleet"),
    SERVICE("서비스 설정", "services"),
    ASSIGNMENT("할당", "assignments"),
    OTHER("기타", "");

    public static final String PBV_TEMPLATE = "pbv-fixed-route";
    public static final String ROBOT_TEMPLATE = "robot-parcel-delivery";

    public final String label;
    public final String folder;

    DocKind(String label, String folder) {
        this.label = label;
        this.folder = folder;
    }

    public static DocKind of(Map<String, Object> doc) {
        Object kind = doc.get("kind");
        if ("Route".equals(kind)) return ROUTE;
        if ("MissionTemplate".equals(kind)) return TEMPLATE;
        if ("OddZoneSet".equals(kind)) return ODD;
        if ("Fleet".equals(kind)) return FLEET;
        if ("ServiceConfig".equals(kind)) return SERVICE;
        if ("Assignment".equals(kind)) return ASSIGNMENT;
        if ("MissionSpec".equals(kind)) {
            Object t = doc.get("template") instanceof Map<?, ?> m ? m.get("name") : null;
            if (PBV_TEMPLATE.equals(t)) return PBV_SPEC;
            if (ROBOT_TEMPLATE.equals(t)) return ROBOT_SPEC;
            // template 대신 service로 서비스 유형만 지정한 주문
            if (doc.get("service") instanceof Map<?, ?> s && s.get("types") instanceof java.util.List<?> types) {
                if (types.equals(java.util.List.of("passenger-transit"))) return PBV_SPEC;
                if (types.equals(java.util.List.of("parcel-delivery"))) return ROBOT_SPEC;
            }
        }
        return OTHER;
    }
}
