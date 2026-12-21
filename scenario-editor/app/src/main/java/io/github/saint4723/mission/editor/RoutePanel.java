package io.github.saint4723.mission.editor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.cell.TextFieldTableCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame.LatLon;

/** 노선 편집: 지도에서 정류장과 경유점을 찍고 끌어 옮기며, 표에서 이름·정차 시간·순서를 고친다. */
final class RoutePanel extends DocPanel {
    private static final Color RETURN = Color.web("#e07b00");

    private final ObservableList<Map<String, Object>> rows = FXCollections.observableArrayList();
    private final TableView<Map<String, Object>> table = new TableView<>(rows);
    private final Label returnNote = new Label();
    private Map<String, Object> selected;
    private boolean refreshing;

    RoutePanel(EditorContext ctx, EditDoc doc, MapView map) {
        super(ctx, doc, map);
    }

    @SuppressWarnings("unchecked")
    private List<Object> stopList() {
        return Docs.ensureList(doc.root, "stops");
    }

    private List<Map<String, Object>> stops() {
        return Docs.maps(doc.root, "stops");
    }

    @Override
    String mapId() {
        for (Map<String, Object> s : stops()) {
            String id = Docs.str(s, "location", "mapId");
            if (id != null) return id;
        }
        return ctx.settings().defaultMapId;
    }

    @Override
    List<Node> toolButtons() {
        ToggleButton add = clickTool("정류장 추가", "지도를 누르면 정류장을 추가합니다 (선택한 정류장이 있으면 그 뒤에). 다시 누르면 끕니다.", this::addStop);
        ToggleButton via = clickTool("경유점 추가", "선택한 정류장에서 다음 정류장까지 지나는 경유점을 지도에서 찍습니다.", this::addVia);
        return List.of(add, via);
    }

    @Override
    Node form() {
        Fields f = new Fields(this::changed);
        Map<String, Object> meta = Docs.ensureMap(doc.root, "metadata");
        f.section("노선 정보");
        f.text("노선 id *", "임무 주문이 routeRef로 가리키는 id. 영문 소문자·숫자·하이픈", meta, "id");
        f.text("이름 *", null, meta, "title");
        f.text("버전 *", "semver (예: 0.1.0)", meta, "version");
        f.area("설명", null, meta, "description");
        f.text("ODD 구역 *", "노선 전체가 속하는 운행 설계 영역 id (예: road-zone)", doc.root, "odd");
        f.choice("노선 형태", "one-way: 종점에서 끝나고 기점으로 빈 차 회송\nround-trip: 종점에서 반대로 승객 운행(1회차=왕복)\nloop: 순환",
                doc.root, "shape", List.of("", "one-way", "round-trip", "loop"));
        f.integer("기본 정차(초)", "정차 시간을 따로 적지 않은 정류장에 쓰는 값", doc.root, "defaultDwellSec");

        f.section("정류장 (운행 순서)");
        buildTable();
        Button up = new Button("▲ 위로");
        up.setOnAction(e -> shift(-1));
        Button down = new Button("▼ 아래로");
        down.setOnAction(e -> shift(1));
        Button del = new Button("삭제");
        del.setOnAction(e -> {
            if (selected != null) removeStop(selected);
        });
        Button clearVia = new Button("경유점 지우기");
        clearVia.setOnAction(e -> {
            if (selected != null && selected.remove("via") != null) {
                changed();
                refreshForm();
            }
        });
        HBox buttons = new HBox(6, up, down, del, clearVia);
        returnNote.setWrapText(true);
        returnNote.getStyleClass().add("hint");
        VBox box = new VBox(6, f.node(), table, buttons, returnNote);
        refreshForm();
        return box;
    }

    private void buildTable() {
        table.setEditable(true);
        table.setPrefHeight(260);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        TableColumn<Map<String, Object>, String> no = new TableColumn<>("#");
        no.setCellValueFactory(c -> new ReadOnlyStringWrapper(Integer.toString(rows.indexOf(c.getValue()) + 1)));
        no.setMaxWidth(40);
        no.setSortable(false);
        TableColumn<Map<String, Object>, String> id = editable("id", "id", false);
        id.setMaxWidth(80);
        TableColumn<Map<String, Object>, String> name = editable("이름", "name", false);
        TableColumn<Map<String, Object>, String> dwell = editable("정차(초)", "dwellSec", true);
        dwell.setMaxWidth(80);
        TableColumn<Map<String, Object>, String> via = new TableColumn<>("경유점");
        via.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().get("via") instanceof List<?> l ? l.size() + "개" : ""));
        via.setMaxWidth(70);
        via.setSortable(false);
        table.getColumns().setAll(List.of(no, id, name, dwell, via));
        table.setPlaceholder(new Label("지도 위 「정류장 추가」를 켜고 지도를 눌러 정류장을 찍으세요"));
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (refreshing) return;
            selected = b;
            map.redraw();
        });
    }

    private TableColumn<Map<String, Object>, String> editable(String title, String key, boolean integer) {
        TableColumn<Map<String, Object>, String> col = new TableColumn<>(title);
        col.setSortable(false);
        col.setCellValueFactory(c -> new ReadOnlyStringWrapper(Fields.str(c.getValue().get(key))));
        col.setCellFactory(TextFieldTableCell.forTableColumn());
        col.setOnEditCommit(e -> {
            Map<String, Object> stop = e.getRowValue();
            String v = e.getNewValue() == null ? "" : e.getNewValue().strip();
            if (v.isEmpty()) stop.remove(key);
            else stop.put(key, integer ? Fields.parseNumber(v, true) : v);
            changed();
            table.refresh();
        });
        return col;
    }

    @Override
    void refreshForm() {
        Map<String, Object> keep = selected;
        refreshing = true;
        try {
            rows.setAll(stops());
            table.refresh();
            table.getSelectionModel().clearSelection();
            if (keep != null && rows.contains(keep)) {
                table.getSelectionModel().select(keep);
                table.scrollTo(keep);
            }
        } finally {
            refreshing = false;
        }
        selected = keep != null && rows.contains(keep) ? keep : null;
        List<Map<String, Object>> back = Docs.maps(doc.root, "returnStops");
        if (!back.isEmpty()) {
            returnNote.setText("복편 정류장 " + back.size() + "개가 따로 정해져 있습니다 (지도의 주황 점선). 복편 점은 지도에서 끌어 옮길 수 있고, 목록 편집은 YAML 탭을 쓰세요.");
        } else if ("round-trip".equals(doc.root.get("shape"))) {
            returnNote.setText("왕복 노선: 복편은 위 정류장을 거꾸로 운행합니다.");
        } else returnNote.setText("");
    }

    private String nextStopId() {
        Set<String> used = new HashSet<>();
        for (Map<String, Object> s : stops()) used.add(String.valueOf(s.get("id")));
        for (Map<String, Object> s : Docs.maps(doc.root, "returnStops")) used.add(String.valueOf(s.get("id")));
        for (int i = 1; ; i++) {
            String id = String.format("S%02d", i);
            if (!used.contains(id)) return id;
        }
    }

    private void addStop(LatLon p) {
        Map<String, Object> stop = new LinkedHashMap<>();
        String id = nextStopId();
        stop.put("id", id);
        stop.put("name", "정류장 " + id.substring(1).replaceFirst("^0", ""));
        stop.put("location", newLocation(p));
        List<Object> list = stopList();
        int at = selected != null ? list.indexOf(selected) + 1 : list.size();
        list.add(at <= 0 ? list.size() : at, stop);
        selected = stop;
    }

    private void addVia(LatLon p) {
        if (selected == null) {
            hint.setText("먼저 표나 지도에서 경유점을 붙일 정류장을 고르세요.");
            return;
        }
        Docs.ensureList(selected, "via").add(newLocation(p));
    }

    private void removeStop(Map<String, Object> stop) {
        if (stopList().remove(stop) || Docs.ensureList(doc.root, "returnStops").remove(stop)) {
            if (Docs.maps(doc.root, "returnStops").isEmpty()) doc.root.remove("returnStops");
            if (selected == stop) selected = null;
            changed();
            refreshForm();
        }
    }

    private void shift(int d) {
        if (selected == null) return;
        List<Object> list = stopList();
        int i = list.indexOf(selected);
        int j = i + d;
        if (i < 0 || j < 0 || j >= list.size()) return;
        list.set(i, list.get(j));
        list.set(j, selected);
        changed();
        refreshForm();
    }

    @Override
    @SuppressWarnings("unchecked")
    List<MapView.Item> items() {
        List<MapView.Item> out = new ArrayList<>();
        List<Map<String, Object>> stops = stops();
        // 왕편 경로: 정류장 → 경유점 → 다음 정류장
        out.add(new MapView.Line(path(stops, "loop".equals(doc.root.get("shape"))), PBV, 4, false, true));
        List<Map<String, Object>> back = Docs.maps(doc.root, "returnStops");
        if (!back.isEmpty()) out.add(new MapView.Line(path(back, false), RETURN, 3, true, true));
        addStopMarkers(out, stops, PBV, "");
        addStopMarkers(out, back, RETURN, "복 ");
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<LatLon> path(List<Map<String, Object>> stops, boolean close) {
        List<LatLon> pts = new ArrayList<>();
        for (Map<String, Object> s : stops) {
            if (!(s.get("location") instanceof Map<?, ?> loc)) continue;
            pts.add(pos((Map<String, Object>) loc));
            for (Object v : s.get("via") instanceof List<?> l ? l : List.of()) {
                if (v instanceof Map<?, ?> m) pts.add(pos((Map<String, Object>) m));
            }
        }
        if (close && pts.size() > 2) pts.add(pts.get(0));
        return pts;
    }

    @SuppressWarnings("unchecked")
    private void addStopMarkers(List<MapView.Item> out, List<Map<String, Object>> stops, Color color, String prefix) {
        int n = 0;
        for (Map<String, Object> s : stops) {
            n++;
            if (!(s.get("location") instanceof Map<?, ?> l)) continue;
            Map<String, Object> loc = (Map<String, Object>) l;
            List<Object> vias = s.get("via") instanceof List<?> vl ? (List<Object>) vl : List.of();
            for (int i = 0; i < vias.size(); i++) {
                if (!(vias.get(i) instanceof Map<?, ?> vm)) continue;
                Map<String, Object> v = (Map<String, Object>) vm;
                int idx = i;
                out.add(new MapView.Marker("via-" + System.identityHashCode(v), pos(v), "", null, color.deriveColor(0, 1, 1.25, 1),
                        MapView.Shape.DIAMOND, 6, false, p -> {
                            move(v, p);
                            changed();
                        }, null, List.of(new MapView.Action("경유점 삭제", () -> {
                            vias.remove(idx);
                            if (vias.isEmpty()) s.remove("via");
                            changed();
                            refreshForm();
                        }))));
            }
            String label = Integer.toString(n);
            String caption = prefix + Fields.str(s.get("name"));
            out.add(new MapView.Marker("stop-" + System.identityHashCode(s), pos(loc), label, caption, color, MapView.Shape.CIRCLE, 11,
                    s == selected, p -> {
                        move(loc, p);
                        changed();
                    }, () -> {
                        selected = s;
                        table.getSelectionModel().select(s);
                        map.redraw();
                    }, List.of(new MapView.Action("정류장 삭제: " + caption, () -> removeStop(s)))));
        }
    }
}
