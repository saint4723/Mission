package io.github.saint4723.mission.core;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 스키마 검증 + 스키마로 표현하기 어려운 의미 검증 (tools/validate.py의 노선·임무 명세 규칙을 옮긴 것).
 * 구조가 틀리면 의미 검증은 하지 않는다.
 */
public final class DocChecker {
    private static final Pattern INPUT_REF = Pattern.compile("\\$\\{inputs\\.([a-zA-Z0-9]+)}");
    private static final String COMMON = "common.schema.json#/$defs/";

    private final MissionRepo repo;

    public DocChecker(MissionRepo repo) {
        this.repo = repo;
    }

    public List<Issue> check(Map<String, Object> doc) {
        List<Issue> errs = new ArrayList<>(repo.schemas().validate(doc));
        if (!errs.isEmpty()) return errs;
        return switch (String.valueOf(doc.get("kind"))) {
            case "Route" -> checkRoute(doc);
            case "MissionSpec" -> checkSpec(doc);
            default -> List.of();
        };
    }

    static List<Issue> checkRoute(Map<String, Object> doc) {
        List<Issue> out = new ArrayList<>();
        for (String key : List.of("stops", "returnStops")) {
            Set<String> seen = new HashSet<>();
            Set<String> dup = new java.util.TreeSet<>();
            for (Map<String, Object> s : Docs.maps(doc, key)) {
                String id = Objects.toString(s.get("id"), "");
                if (!seen.add(id)) dup.add(id);
            }
            if (!dup.isEmpty()) out.add(new Issue(key, "정류장 id 중복: " + dup));
        }
        return out;
    }

    List<Issue> checkSpec(Map<String, Object> doc) {
        Map<String, Object> params = Docs.map(doc, "params");
        if (doc.containsKey("service")) return checkService(doc, params);
        Map<String, Object> tpl = repo.templateFor(doc);
        if (tpl == null) {
            return List.of(new Issue("template", "템플릿을 찾을 수 없음: " + Docs.str(doc, "template", "name") + "@"
                    + Docs.str(doc, "template", "version") + " (templates/ 확인)"));
        }
        return checkParams(tpl, params);
    }

    private List<Issue> checkService(Map<String, Object> doc, Map<String, Object> params) {
        List<?> types = Docs.get(doc, "service", "types") instanceof List<?> l ? l : List.of();
        Map<String, Map<String, Object>> cands = new LinkedHashMap<>();
        Set<String> names = new java.util.TreeSet<>();
        for (Map<String, Object> t : repo.templates().values()) names.add(Docs.str(t, "metadata", "name"));
        for (String n : names) {
            Map<String, Object> t = repo.latestTemplate(n);
            if (types.contains(Docs.str(t, "metadata", "serviceType"))) cands.put(n, t);
        }
        if (cands.isEmpty()) return List.of(new Issue("service", "service 조건에 맞는 템플릿이 없음: " + types));
        List<Issue> errs = new ArrayList<>();
        Set<String> known = new HashSet<>();
        cands.values().forEach(t -> known.addAll(Docs.map(t, "inputs").keySet()));
        for (String k : params.keySet()) if (!known.contains(k)) errs.add(new Issue("params/" + k, "어느 후보 템플릿에도 없는 파라미터"));
        boolean anyOk = false;
        List<Issue> detail = new ArrayList<>();
        for (var e : cands.entrySet()) {
            Map<String, Object> inputs = Docs.map(e.getValue(), "inputs");
            Map<String, Object> sub = new LinkedHashMap<>();
            params.forEach((k, v) -> {
                if (inputs.containsKey(k)) sub.put(k, v);
            });
            List<Issue> r = checkParams(e.getValue(), sub);
            if (r.isEmpty()) anyOk = true;
            r.forEach(i -> detail.add(new Issue(i.path(), e.getKey() + ": " + i.message())));
        }
        if (!anyOk) {
            errs.add(new Issue("params", "이 params로 수행할 수 있는 후보 템플릿이 없음"));
            errs.addAll(detail);
        }
        return errs;
    }

    List<Issue> checkParams(Map<String, Object> tpl, Map<String, Object> params) {
        List<Issue> errs = new ArrayList<>();
        Map<String, Object> inputs = Docs.map(tpl, "inputs");
        for (var e : inputs.entrySet()) {
            Map<String, Object> spec = asMap(e.getValue());
            boolean required = !Boolean.FALSE.equals(spec.get("required"));
            if (required && !spec.containsKey("default") && !params.containsKey(e.getKey())) {
                errs.add(new Issue("params/" + e.getKey(), "필수 파라미터 누락"));
            }
        }
        for (var e : params.entrySet()) {
            String name = e.getKey();
            Object v = e.getValue();
            if (!inputs.containsKey(name)) {
                errs.add(new Issue("params/" + name, "템플릿에 없는 파라미터"));
                continue;
            }
            Map<String, Object> spec = asMap(inputs.get(name));
            String type = String.valueOf(spec.get("type"));
            if (!typeOk(type, v)) {
                String what = switch (type) {
                    case "routeRef" -> "routes/에 없는 노선";
                    case "datetime" -> "날짜·시각 형식(예: 2027-03-02T07:00:00+09:00)이 아님";
                    default -> type + " 타입이 아님";
                };
                errs.add(new Issue("params/" + name, what + " (" + v + ")"));
                continue;
            }
            if (spec.get("enum") instanceof List<?> en && !en.contains(v)) {
                errs.add(new Issue("params/" + name, v + "는 허용 값 " + en + "에 없음"));
            }
            if (v instanceof Number n && !(v instanceof Boolean)) {
                if (spec.get("minimum") instanceof Number min && n.doubleValue() < min.doubleValue()) {
                    errs.add(new Issue("params/" + name, v + " < 최솟값 " + min));
                }
                if (spec.get("maximum") instanceof Number max && n.doubleValue() > max.doubleValue()) {
                    errs.add(new Issue("params/" + name, v + " > 최댓값 " + max));
                }
            }
        }
        if (!errs.isEmpty()) return errs;
        // 반복 횟수(repeat.count)가 복제 수(replicas.count)보다 작으면 회차를 받지 못하는 차량이 생김
        String rep = inputRef(Docs.get(tpl, "replicas", "count"));
        for (Map<String, Object> t : Docs.maps(tpl, "tasks")) {
            String cnt = inputRef(Docs.get(t, "repeat", "count"));
            if (rep != null && cnt != null && params.get(rep) instanceof Integer r && params.get(cnt) instanceof Integer c && c < r) {
                errs.add(new Issue("params/" + cnt, cnt + "(" + c + ")가 " + rep + "(" + r + ")보다 작아 회차를 받지 못하는 차량이 생김"));
            }
        }
        return errs;
    }

    private boolean typeOk(String type, Object v) {
        return switch (type) {
            case "integer" -> v instanceof Integer || v instanceof Long;
            case "number" -> v instanceof Number;
            case "boolean" -> v instanceof Boolean;
            case "string", "zoneRef", "duration" -> v instanceof String;
            case "datetime" -> v instanceof String s && isDateTime(s);
            case "routeRef" -> v instanceof String s && repo.routes().containsKey(s);
            case "location" -> repo.schemas().isValid(COMMON + "location", v);
            case "parcel" -> repo.schemas().isValid(COMMON + "parcel", v);
            default -> true;
        };
    }

    public static boolean isDateTime(String s) {
        try {
            OffsetDateTime.parse(s);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static String inputRef(Object expr) {
        if (!(expr instanceof String s)) return null;
        Matcher m = INPUT_REF.matcher(s);
        return m.matches() ? m.group(1) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }
}
