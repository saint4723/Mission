package io.github.saint4723.mission.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 맵·리스트 트리로 읽은 문서를 다루는 도우미. */
public final class Docs {
    private Docs() {}

    public static Object get(Map<String, Object> doc, String... path) {
        Object cur = doc;
        for (String k : path) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(k);
        }
        return cur;
    }

    public static String str(Map<String, Object> doc, String... path) {
        Object v = get(doc, path);
        return v == null ? null : v.toString();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Map<String, Object> doc, String... path) {
        Object v = get(doc, path);
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> maps(Map<String, Object> doc, String... path) {
        Object v = get(doc, path);
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        return out;
    }

    /** path의 맵을 만들어 가며 돌려준다 (없으면 빈 맵을 넣는다). */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> ensureMap(Map<String, Object> doc, String... path) {
        Map<String, Object> cur = doc;
        for (String k : path) {
            Object v = cur.get(k);
            if (!(v instanceof Map<?, ?>)) {
                v = new LinkedHashMap<String, Object>();
                cur.put(k, v);
            }
            cur = (Map<String, Object>) v;
        }
        return cur;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> ensureList(Map<String, Object> parent, String key) {
        Object v = parent.get(key);
        if (!(v instanceof List<?>)) {
            v = new ArrayList<>();
            parent.put(key, v);
        }
        return (List<Object>) v;
    }

    /** 값을 넣는다. value가 null이거나 빈 문자열이면 키를 지운다. */
    public static void put(Map<String, Object> parent, String key, Object value) {
        if (value == null || value instanceof String s && s.isEmpty()) parent.remove(key);
        else parent.put(key, value);
    }

    public static Double num(Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }
}
