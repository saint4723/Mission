package io.github.saint4723.mission.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.resolver.Resolver;

/**
 * 임무 정의 파일 YAML 읽기·쓰기.
 *
 * <p>tools/validate.py(PyYAML)와 같은 YAML 1.1 규칙으로 읽는다. 그래서 {@code on}, {@code yes}나 날짜처럼 보이는
 * 문자열은 쓸 때 따옴표를 붙인다. 쓰기는 저장소 파일과 같은 서식(들여쓰기 2칸, 위치처럼 작은 맵은 한 줄 흐름 표기)을 따른다.
 * 파일 맨 앞의 주석 줄은 {@link #header(String)}로 꺼내 다시 쓸 때 붙인다. 그 밖의 주석은 보존하지 않는다.
 */
public final class Yaml11 {
    private static final Resolver RESOLVER = new Resolver();
    private static final Pattern PLAIN_SAFE = Pattern.compile("^[^\\-?:,\\[\\]{}#&*!|>'\"%@`\\s][^\\n]*$");

    private Yaml11() {}

    /** YAML 문서를 맵·리스트·스칼라 트리로 읽는다. 맵은 키 순서를 지킨다. */
    public static Object load(String text) {
        LoaderOptions opts = new LoaderOptions();
        opts.setAllowDuplicateKeys(false);
        Yaml yaml = new Yaml(new SafeConstructor(opts));
        return yaml.load(text);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> loadMap(String text) {
        Object o = load(text);
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new IllegalArgumentException("YAML 최상위가 맵이 아닙니다");
    }

    /** 파일 맨 앞의 주석·빈 줄 묶음. 다시 저장할 때 그대로 붙인다. */
    public static String header(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            String t = line.strip();
            if (t.startsWith("#") || (t.isEmpty() && !sb.isEmpty())) sb.append(line.stripTrailing()).append('\n');
            else break;
        }
        // 끝의 빈 줄은 하나만 남긴다
        String h = sb.toString().replaceAll("\\n{3,}$", "\n\n");
        return h;
    }

    /** 트리를 YAML 텍스트로 쓴다. header는 맨 앞에 그대로 붙는다(없으면 빈 문자열). */
    public static String dump(Map<String, Object> root, String header) {
        StringBuilder sb = new StringBuilder();
        if (header != null && !header.isEmpty()) {
            sb.append(header);
            if (!header.endsWith("\n")) sb.append('\n');
        }
        writeMap(sb, root, 0);
        return sb.toString();
    }

    private static void indent(StringBuilder sb, int n) {
        sb.append(" ".repeat(n));
    }

    private static void writeMap(StringBuilder sb, Map<String, Object> map, int ind) {
        for (Map.Entry<String, Object> e : map.entrySet()) {
            indent(sb, ind);
            sb.append(key(e.getKey())).append(':');
            writeValueAfterKey(sb, e.getValue(), ind);
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeValueAfterKey(StringBuilder sb, Object v, int ind) {
        if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) sb.append(" {}\n");
            else if (ind > 0 && isFlowMap(m)) sb.append(' ').append(flow(v)).append('\n'); // 최상위 블록은 항상 펼쳐 쓴다
            else {
                sb.append('\n');
                writeMap(sb, (Map<String, Object>) m, ind + 2);
            }
        } else if (v instanceof List<?> l) {
            if (l.isEmpty()) sb.append(" []\n");
            else if (isFlowList(l)) sb.append(' ').append(flow(v)).append('\n');
            else {
                sb.append('\n');
                writeList(sb, l, ind + 2);
            }
        } else {
            sb.append(' ').append(scalar(v)).append('\n');
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeList(StringBuilder sb, List<?> list, int ind) {
        for (Object item : list) {
            indent(sb, ind);
            sb.append("- ");
            if (item instanceof Map<?, ?> m && !m.isEmpty() && !isFlowMap(m)) {
                // 첫 키는 "- " 뒤에, 나머지는 같은 열에 맞춘다
                StringBuilder inner = new StringBuilder();
                writeMap(inner, (Map<String, Object>) m, ind + 2);
                sb.append(inner.substring(ind + 2));
            } else if (item instanceof Map<?, ?> || item instanceof List<?> l && (l.isEmpty() || isFlowList(l))) {
                sb.append(flow(item)).append('\n');
            } else if (item instanceof List<?> l) {
                sb.append('\n');
                writeList(sb, l, ind + 2);
            } else {
                sb.append(scalar(item)).append('\n');
            }
        }
    }

    private static boolean isScalar(Object v) {
        return !(v instanceof Map<?, ?>) && !(v instanceof List<?>);
    }

    /** 스칼라 값만 가진 작은 맵(위치, 화물 등)은 한 줄로 쓴다. */
    private static boolean isFlowMap(Map<?, ?> m) {
        if (m.size() > 6) return false;
        for (Object v : m.values()) if (!isScalar(v)) return false;
        return flow(m).length() <= 90;
    }

    private static boolean isFlowList(List<?> l) {
        // 스칼라만 있는 짧은 리스트(예: requires: [navigate.road])만 한 줄로. 맵 원소는 줄마다 "- { … }"로 쓴다
        for (Object v : l) if (!isScalar(v)) return false;
        return flow(l).length() <= 90;
    }

    private static String flow(Object v) {
        if (v instanceof Map<?, ?> m) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<?, ?> e : m.entrySet()) parts.add(key(String.valueOf(e.getKey())) + ": " + flowScalar(e.getValue()));
            return "{ " + String.join(", ", parts) + " }";
        }
        if (v instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            for (Object o : l) parts.add(o instanceof Map<?, ?> || o instanceof List<?> ? flow(o) : flowScalar(o));
            return "[" + String.join(", ", parts) + "]";
        }
        return scalar(v);
    }

    private static String flowScalar(Object v) {
        if (v instanceof Map<?, ?> || v instanceof List<?>) return flow(v);
        String s = scalar(v);
        // 흐름 표기 안에서는 , [ ] { } 가 구분자라 따옴표가 필요하다
        if (v instanceof String str && !s.startsWith("\"") && str.matches(".*[,\\[\\]{}].*")) return quote(str);
        return s;
    }

    private static String key(String k) {
        return needsQuote(k) ? quote(k) : k;
    }

    /** 스칼라 한 개를 YAML 표기로. */
    public static String scalar(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean b) return b.toString();
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof java.math.BigInteger) return v.toString();
        if (v instanceof Number n) return number(n.doubleValue());
        String s = v.toString();
        return needsQuote(s) ? quote(s) : s;
    }

    static String number(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return d > 0 ? ".inf" : d < 0 ? "-.inf" : ".nan";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        return new BigDecimal(Double.toString(d)).stripTrailingZeros().toPlainString();
    }

    private static boolean needsQuote(String s) {
        if (s.isEmpty()) return true;
        if (!PLAIN_SAFE.matcher(s).matches()) return true;
        if (s.contains(": ") || s.contains(" #") || s.endsWith(":") || !s.equals(s.strip())) return true;
        // YAML 1.1에서 문자열이 아닌 것으로 읽히는 값(on, yes, 1.5, 2027-03-02 …)
        Tag t = RESOLVER.resolve(org.yaml.snakeyaml.nodes.NodeId.scalar, s, true);
        return !Tag.STR.equals(t);
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /** 깊은 복사 (맵 순서 유지). */
    @SuppressWarnings("unchecked")
    public static <T> T deepCopy(T v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, x) -> out.put(String.valueOf(k), deepCopy(x)));
            return (T) out;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            l.forEach(x -> out.add(deepCopy(x)));
            return (T) out;
        }
        return v;
    }
}
