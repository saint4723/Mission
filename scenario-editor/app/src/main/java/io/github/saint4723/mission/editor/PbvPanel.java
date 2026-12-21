package io.github.saint4723.mission.editor;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.paint.Color;

import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame.LatLon;
import io.github.saint4723.mission.core.Timetable;

/** PBV 정기 노선 운행 주문: 노선을 고르고 차고지를 지도에서 찍으며, 운행표를 미리 본다. */
final class PbvPanel extends DocPanel {
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("M/d HH:mm");
    private final Label depotLabel = new Label();
    private final ObservableList<Timetable.Trip> trips = FXCollections.observableArrayList();
    private final Label tripSummary = new Label();
    private ComboBox<String> routeBox;

    PbvPanel(EditorContext ctx, EditDoc doc, MapView map) {
        super(ctx, doc, map);
    }

    private Map<String, Object> params() {
        return Docs.ensureMap(doc.root, "params");
    }

    private Map<String, Object> route() {
        Object id = params().get("route");
        return id == null ? null : ctx.route(id.toString());
    }

    private Map<String, Object> template() {
        Map<String, Object> t = ctx.repo().templateFor(doc.root);
        return t != null ? t : ctx.repo().latestTemplate(DocKind.PBV_TEMPLATE);
    }

    @Override
    String mapId() {
        String id = Docs.str(params(), "depot", "mapId");
        if (id != null) return id;
        Map<String, Object> r = route();
        if (r != null) for (Map<String, Object> s : Docs.maps(r, "stops")) {
            String m = Docs.str(s, "location", "mapId");
            if (m != null) return m;
        }
        return ctx.settings().defaultMapId;
    }

    @Override
    List<Node> toolButtons() {
        ToggleButton depot = clickTool("차고지 지정", "지도를 눌러 차고지 위치를 정합니다.", p -> {
            Map<String, Object> loc = locOrNull(params(), "depot");
            if (loc == null) params().put("depot", newLocation(p));
            else move(loc, p);
        });
        return List.of(depot);
    }

    @Override
    Node form() {
        Fields f = new Fields(this::changed);
        Map<String, Object> meta = Docs.ensureMap(doc.root, "metadata");
        Map<String, Object> tpl = template();
        f.section("주문 정보");
        f.text("임무 id *", "주문 하나를 가리키는 id (예: PBV-R01-20270302-AM)", meta, "id");
        Map<String, Object> by = Docs.ensureMap(meta, "requestedBy");
        f.choice("요청 주체 *", null, by, "role", List.of("operator", "scheduler", "municipality", "serviceProvider", "citizen"));
        f.text("요청자 id", null, by, "id");
        f.dateTime("작성 시각", null, meta, "createdAt");
        Map<String, Object> t = Docs.ensureMap(doc.root, "template");
        List<String> versions = ctx.repo().templateVersions(DocKind.PBV_TEMPLATE);
        f.choice("템플릿 버전", "templates/의 pbv-fixed-route 버전", t, "version", versions.isEmpty() ? List.of("") : versions);

        f.section("운행 계획");
        Map<String, Object> p = params();
        routeBox = f.choice("노선 *", Fields.inputHelp(tpl, "route") + "\n새 노선은 먼저 저장해야 검증을 통과합니다.", p, "route", ctx.routeIds());
        routeBox.valueProperty().addListener((o, a, b) -> map.redraw());
        f.integer("운행 횟수 *", Fields.inputHelp(tpl, "tripCount"), p, "tripCount");
        f.integer("투입 차량 수 *", Fields.inputHelp(tpl, "vehicleCount"), p, "vehicleCount");
        f.dateTime("첫 출발 시각 *", Fields.inputHelp(tpl, "firstDepartureTime"), p, "firstDepartureTime");
        f.number("배차 간격(분) *", Fields.inputHelp(tpl, "headwayMin"), p, "headwayMin");
        f.row("차고지 *", Fields.inputHelp(tpl, "depot") + "\n지도 위 「차고지 지정」으로 찍거나 점을 끌어 옮깁니다.", depotLabel);
        f.section("차량 조건");
        f.integer("최소 승객 정원 *", Fields.inputHelp(tpl, "minPassengerCapacity"), p, "minPassengerCapacity");
        f.integer("최소 배터리(%) *", Fields.inputHelp(tpl, "minBatteryPct"), p, "minBatteryPct");
        f.section("기타");
        f.integer("우선순위", "1이 가장 높음 (1~9, 기본 5)", doc.root, "priority");
        f.dateTime("완료 기한", "선택", doc.root, "deadline");
        refreshForm();
        return f.node();
    }

    @Override
    void refreshForm() {
        depotLabel.setText(describe(locOrNull(params(), "depot"), frame()));
        trips.setAll(Timetable.of(params()));
        if (trips.isEmpty()) tripSummary.setText("운행 횟수, 차량 수, 첫 출발 시각, 배차 간격을 채우면 운행표가 보입니다.");
        else {
            Timetable.Trip last = trips.get(trips.size() - 1);
            tripSummary.setText(String.format("%d회 운행, 차량 %s대. 마지막 회차 출발 %s. 회차는 차량에 순서대로 나눠 배정됩니다.",
                    trips.size(), Fields.str(params().get("vehicleCount")), last.departure().format(HM)));
        }
    }

    @Override
    void repoReloaded() {
        if (routeBox != null) {
            String cur = routeBox.getValue();
            quietly(() -> {
                routeBox.getItems().setAll(ctx.routeIds());
                if (cur != null && !routeBox.getItems().contains(cur)) routeBox.getItems().add(cur);
                routeBox.setValue(cur);
            });
        }
    }

    @Override
    List<Tab> extraTabs() {
        TableView<Timetable.Trip> table = new TableView<>(trips);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        TableColumn<Timetable.Trip, String> no = new TableColumn<>("회차");
        no.setCellValueFactory(c -> new ReadOnlyStringWrapper(Integer.toString(c.getValue().index())));
        TableColumn<Timetable.Trip, String> veh = new TableColumn<>("차량");
        veh.setCellValueFactory(c -> new ReadOnlyStringWrapper("차량 " + c.getValue().vehicle()));
        TableColumn<Timetable.Trip, String> dep = new TableColumn<>("첫 정류장 출발");
        dep.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().departure().format(HM)));
        table.getColumns().setAll(List.of(no, veh, dep));
        table.setPlaceholder(new Label("운행표 없음"));
        BorderPane box = new BorderPane(table);
        tripSummary.getStyleClass().add("hint");
        box.setTop(tripSummary);
        return List.of(new Tab("운행표", box));
    }

    @Override
    @SuppressWarnings("unchecked")
    List<MapView.Item> items() {
        List<MapView.Item> out = new ArrayList<>();
        Map<String, Object> route = route();
        LatLon first = null;
        if (route != null) {
            List<LatLon> pts = new ArrayList<>();
            List<Map<String, Object>> stops = Docs.maps(route, "stops");
            for (Map<String, Object> s : stops) {
                if (!(s.get("location") instanceof Map<?, ?> l)) continue;
                pts.add(pos((Map<String, Object>) l));
                for (Object v : s.get("via") instanceof List<?> vl ? vl : List.of()) {
                    if (v instanceof Map<?, ?> m) pts.add(pos((Map<String, Object>) m));
                }
            }
            if ("loop".equals(route.get("shape")) && pts.size() > 2) pts.add(pts.get(0));
            if (!pts.isEmpty()) first = pts.get(0);
            out.add(new MapView.Line(pts, PBV.deriveColor(0, 1, 1, 0.75), 4, false, true));
            int n = 0;
            for (Map<String, Object> s : stops) {
                n++;
                if (s.get("location") instanceof Map<?, ?> l) {
                    out.add(new MapView.Marker("stop" + n, pos((Map<String, Object>) l), Integer.toString(n), Fields.str(s.get("name")),
                            PBV, MapView.Shape.CIRCLE, 10, false, null, null, List.of()));
                }
            }
        }
        Map<String, Object> depot = locOrNull(params(), "depot");
        if (depot != null) {
            LatLon d = pos(depot);
            if (first != null) out.add(0, new MapView.Line(List.of(d, first), GRAY, 2.5, true, true));
            out.add(new MapView.Marker("depot", d, "G", "차고지", Color.web("#37474f"), MapView.Shape.SQUARE, 10, false, p -> {
                move(depot, p);
                changed();
            }, null, List.of()));
        }
        return out;
    }
}
