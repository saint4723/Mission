package io.github.saint4723.mission.editor;

import java.util.List;
import java.util.Map;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;

/**
 * 폼 칸을 문서 트리(맵)의 값에 묶는 도우미. 칸을 고치면 바로 트리에 쓰고 onChange를 부른다.
 * 숫자 칸에 숫자가 아닌 것을 넣으면 문자열 그대로 써서 검증 목록에 오류로 보이게 한다.
 */
final class Fields {
    private final GridPane grid = new GridPane();
    private final Runnable onChange;
    private int row;

    Fields(Runnable onChange) {
        this.onChange = onChange;
        grid.setHgap(8);
        grid.setVgap(6);
        grid.setPadding(new Insets(4, 0, 8, 0));
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setMinWidth(120);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        c1.setFillWidth(true);
        grid.getColumnConstraints().addAll(c0, c1);
    }

    GridPane node() {
        return grid;
    }

    void section(String title) {
        Label l = new Label(title);
        l.getStyleClass().add("section");
        grid.add(l, 0, row++, 2, 1);
    }

    void row(String label, String help, Node control) {
        Label l = new Label(label);
        if (help != null && !help.isBlank()) {
            Tooltip t = new Tooltip(help);
            t.setWrapText(true);
            t.setMaxWidth(360);
            l.setTooltip(t);
            l.setText(label + " ⓘ");
            if (control instanceof javafx.scene.control.Control c) c.setTooltip(t);
        }
        grid.add(l, 0, row);
        grid.add(control, 1, row++);
        if (control instanceof javafx.scene.layout.Region r) r.setMaxWidth(Double.MAX_VALUE);
    }

    TextField text(String label, String help, Map<String, Object> parent, String key) {
        TextField f = new TextField(str(parent.get(key)));
        f.textProperty().addListener((o, a, b) -> {
            put(parent, key, b.strip());
            onChange.run();
        });
        row(label, help, f);
        return f;
    }

    TextArea area(String label, String help, Map<String, Object> parent, String key) {
        TextArea f = new TextArea(str(parent.get(key)));
        f.setPrefRowCount(2);
        f.setWrapText(true);
        f.textProperty().addListener((o, a, b) -> {
            put(parent, key, b.strip());
            onChange.run();
        });
        row(label, help, f);
        return f;
    }

    /** 정수 칸. 비우면 키를 지운다. */
    TextField integer(String label, String help, Map<String, Object> parent, String key) {
        TextField f = new TextField(str(parent.get(key)));
        f.setPromptText("정수");
        f.textProperty().addListener((o, a, b) -> {
            put(parent, key, parseNumber(b, true));
            onChange.run();
        });
        row(label, help, f);
        return f;
    }

    TextField number(String label, String help, Map<String, Object> parent, String key) {
        TextField f = new TextField(str(parent.get(key)));
        f.setPromptText("숫자");
        f.textProperty().addListener((o, a, b) -> {
            put(parent, key, parseNumber(b, false));
            onChange.run();
        });
        row(label, help, f);
        return f;
    }

    TextField dateTime(String label, String help, Map<String, Object> parent, String key) {
        TextField f = text(label, help, parent, key);
        f.setPromptText("예: 2027-03-02T07:00:00+09:00");
        return f;
    }

    /** 고르는 칸. 첫 항목이 빈 문자열이면 "지정 안 함"(키 지움)이다. */
    ComboBox<String> choice(String label, String help, Map<String, Object> parent, String key, List<String> options) {
        ComboBox<String> c = new ComboBox<>();
        c.getItems().addAll(options);
        Object cur = parent.get(key);
        if (cur != null && !c.getItems().contains(cur.toString())) c.getItems().add(cur.toString());
        c.setValue(cur == null ? "" : cur.toString());
        c.valueProperty().addListener((o, a, b) -> {
            put(parent, key, b == null ? "" : b);
            onChange.run();
        });
        row(label, help, c);
        return c;
    }

    CheckBox flag(String label, String help, Map<String, Object> parent, String key) {
        CheckBox c = new CheckBox();
        c.setSelected(Boolean.TRUE.equals(parent.get(key)));
        c.selectedProperty().addListener((o, a, b) -> {
            if (b) parent.put(key, true);
            else parent.remove(key);
            onChange.run();
        });
        row(label, help, c);
        return c;
    }

    static String str(Object v) {
        if (v == null) return "";
        if (v instanceof Double d && d == Math.rint(d)) return Long.toString(d.longValue());
        return v.toString();
    }

    static Object parseNumber(String s, boolean integer) {
        String t = s.strip();
        if (t.isEmpty()) return null;
        try {
            if (integer) return Integer.parseInt(t);
            double d = Double.parseDouble(t);
            return d == Math.rint(d) && !t.contains(".") ? (Object) (int) d : (Object) d;
        } catch (NumberFormatException e) {
            return t; // 숫자가 아니면 문자열로 둬서 검증 오류로 보이게
        }
    }

    private static void put(Map<String, Object> parent, String key, Object v) {
        if (v == null || v instanceof String s && s.isEmpty()) parent.remove(key);
        else parent.put(key, v);
    }

    /** 템플릿 입력(inputs)의 설명. */
    static String inputHelp(Map<String, Object> template, String input) {
        if (template == null) return null;
        Object inputs = template.get("inputs");
        if (inputs instanceof Map<?, ?> m && m.get(input) instanceof Map<?, ?> spec) {
            Object d = spec.get("description");
            StringBuilder sb = new StringBuilder(d == null ? "" : d.toString());
            if (spec.get("minimum") != null) sb.append("\n최솟값 ").append(spec.get("minimum"));
            if (spec.get("maximum") != null) sb.append(", 최댓값 ").append(spec.get("maximum"));
            if (spec.get("default") != null) sb.append("\n기본값 ").append(spec.get("default"));
            if (Boolean.FALSE.equals(spec.get("required"))) sb.append(" (선택)");
            return sb.toString();
        }
        return null;
    }
}
