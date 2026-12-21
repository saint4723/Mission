package io.github.saint4723.mission.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.GeoFrame.LatLon;

/** 문서 종류별 편집 화면의 공통 부분: 지도 도구, 폼, 지도에 그릴 것, 아래쪽 추가 탭. */
abstract class DocPanel {
    static final Color PBV = Color.web("#1e63c6");
    static final Color ROBOT = Color.web("#1f9a4a");
    static final Color GRAY = Color.web("#6b6f76");

    final EditorContext ctx;
    final EditDoc doc;
    final MapView map;
    final ToggleGroup tools = new ToggleGroup();
    final Label hint = new Label();
    private boolean suppress;

    DocPanel(EditorContext ctx, EditDoc doc, MapView map) {
        this.ctx = ctx;
        this.doc = doc;
        this.map = map;
        tools.selectedToggleProperty().addListener((o, a, b) -> {
            if (b == null) {
                map.setClickHandler(null);
                hint.setText(defaultHint());
            }
        });
    }

    /** 폼 (오른쪽). */
    abstract Node form();

    /** 지도에 그릴 마커와 선. */
    abstract List<MapView.Item> items();

    /** 지도 위 도구 줄의 앞부분 (문서 종류별 도구). */
    abstract List<Node> toolButtons();

    /** 아래쪽에 더할 탭 (예: 운행표). */
    List<Tab> extraTabs() {
        return List.of();
    }

    /** 지도에서 바뀐 값을 폼에 다시 보여 준다. */
    void refreshForm() {}

    /** 저장소가 다시 읽혔을 때 (참조 목록 갱신). */
    void repoReloaded() {}

    String defaultHint() {
        return "배경을 끌어 이동, 휠로 확대·축소, 점을 끌어 옮기기, 오른쪽 클릭으로 삭제";
    }

    /** 모든 위치를 화면에 맞춘다. */
    void fitAll() {
        List<LatLon> pts = new ArrayList<>();
        for (MapView.Item it : items()) {
            if (it instanceof MapView.Marker m) pts.add(m.pos());
            if (it instanceof MapView.Line l) pts.addAll(l.points());
        }
        if (pts.isEmpty()) map.center(frame().toLatLon(0, 0), 15); // 지도 원점
        else map.fit(pts);
    }

    /** 도구 줄 전체. */
    Node toolbar() {
        HBox box = new HBox(6);
        box.getStyleClass().add("map-tools");
        box.getChildren().addAll(toolButtons());
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        Button fit = new Button("전체 보기");
        fit.setOnAction(e -> fitAll());
        Button zin = new Button("+");
        zin.setOnAction(e -> map.zoomBy(1));
        Button zout = new Button("−");
        zout.setOnAction(e -> map.zoomBy(-1));
        box.getChildren().addAll(grow, fit, zin, zout);
        hint.setText(defaultHint());
        hint.getStyleClass().add("hint");
        return new javafx.scene.layout.VBox(box, hint);
    }

    /** 지도를 누르면 handler를 부르는 도구 버튼. */
    ToggleButton clickTool(String label, String help, java.util.function.Consumer<LatLon> handler) {
        ToggleButton b = new ToggleButton(label);
        b.setToggleGroup(tools);
        b.selectedProperty().addListener((o, a, on) -> {
            if (on) {
                map.setClickHandler(p -> {
                    handler.accept(p);
                    changed();
                    refreshForm();
                });
                hint.setText(help);
            }
        });
        return b;
    }

    /** 값이 바뀌었을 때: 지도·YAML·검증·탭 제목 갱신. */
    void changed() {
        if (suppress) return;
        doc.dirty = true;
        ctx.docChanged(this);
    }

    /** 폼을 다시 채우는 동안 칸 변경 알림을 막는다. */
    void quietly(Runnable r) {
        boolean s = suppress;
        suppress = true;
        try {
            r.run();
        } finally {
            suppress = s;
        }
    }

    // ---- 위치 값 도우미 ------------------------------------------------------

    /** 문서에서 쓰는 지도 id: 이미 있는 위치의 mapId, 없으면 설정의 기본값. */
    abstract String mapId();

    GeoFrame frame() {
        return ctx.frameFor(mapId(), doc.root);
    }

    LatLon pos(Map<String, Object> loc) {
        return frame().latLonOf(loc);
    }

    /** loc 맵을 새 위경도로 옮긴다. */
    void move(Map<String, Object> loc, LatLon p) {
        frame().move(loc, p.lat(), p.lon(), ctx.settings().writeLatLon);
    }

    Map<String, Object> newLocation(LatLon p) {
        return frame().location(p.lat(), p.lon(), ctx.settings().writeLatLon);
    }

    static String describe(Map<String, Object> loc, GeoFrame frame) {
        if (loc == null || loc.isEmpty()) return "지정 안 됨";
        LatLon p = frame.latLonOf(loc);
        return String.format("%.6f, %.6f  (x %s, y %s)", p.lat(), p.lon(), Fields.str(loc.get("x")), Fields.str(loc.get("y")));
    }

    static Map<String, Object> locOrNull(Map<String, Object> parent, String key) {
        Object v = parent.get(key);
        @SuppressWarnings("unchecked")
        Map<String, Object> m = v instanceof Map<?, ?> mm ? (Map<String, Object>) mm : null;
        return m != null && Docs.num(m.get("x")) != null && Docs.num(m.get("y")) != null ? m : null;
    }
}
