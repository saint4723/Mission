package io.github.saint4723.mission.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.paint.Color;

import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame.LatLon;

/** 실외 배송로봇 단독 배송 주문: 픽업지·수령지·거점을 지도에서 찍고 화물과 조건을 채운다. */
final class RobotPanel extends DocPanel {
    private static final Color PICKUP = Color.web("#1f9a4a");
    private static final Color DEST = Color.web("#d23c3c");
    private static final Color BASE = Color.web("#5f6b7a");

    private final Label pickupLabel = new Label();
    private final Label destLabel = new Label();
    private final Label baseLabel = new Label();
    private TextField deadlineField;

    RobotPanel(EditorContext ctx, EditDoc doc, MapView map) {
        super(ctx, doc, map);
    }

    private Map<String, Object> params() {
        return Docs.ensureMap(doc.root, "params");
    }

    private Map<String, Object> template() {
        Map<String, Object> t = ctx.repo().templateFor(doc.root);
        return t != null ? t : ctx.repo().latestTemplate(DocKind.ROBOT_TEMPLATE);
    }

    @Override
    String mapId() {
        for (String k : List.of("pickup", "destination", "base")) {
            String id = Docs.str(params(), k, "mapId");
            if (id != null) return id;
        }
        return ctx.settings().defaultMapId;
    }

    private ToggleButton placeTool(String label, String key) {
        return clickTool(label + " 지정", "지도를 눌러 " + label + " 위치를 정합니다.", p -> {
            Map<String, Object> loc = locOrNull(params(), key);
            if (loc == null) params().put(key, newLocation(p));
            else move(loc, p);
        });
    }

    @Override
    List<Node> toolButtons() {
        return List.of(placeTool("픽업지", "pickup"), placeTool("수령지", "destination"), placeTool("거점", "base"));
    }

    @Override
    Node form() {
        Fields f = new Fields(this::changed);
        Map<String, Object> meta = Docs.ensureMap(doc.root, "metadata");
        Map<String, Object> tpl = template();
        f.section("주문 정보");
        f.text("주문 id *", "배송 1건 = 임무 1건 (예: ORD-1024)", meta, "id");
        Map<String, Object> by = Docs.ensureMap(meta, "requestedBy");
        f.choice("요청 주체 *", null, by, "role", List.of("serviceProvider", "citizen", "operator", "municipality", "scheduler"));
        f.text("요청자 id", "상점, 서비스 제공자 id 등", by, "id");
        f.dateTime("작성 시각", null, meta, "createdAt");
        Map<String, Object> t = Docs.ensureMap(doc.root, "template");
        List<String> versions = ctx.repo().templateVersions(DocKind.ROBOT_TEMPLATE);
        f.choice("템플릿 버전", "templates/의 robot-parcel-delivery 버전", t, "version", versions.isEmpty() ? List.of("") : versions);

        Map<String, Object> p = params();
        f.section("장소 (지도 위 버튼으로 찍기)");
        f.row("픽업지 *", Fields.inputHelp(tpl, "pickup"), pickupLabel);
        f.row("수령지 *", Fields.inputHelp(tpl, "destination"), destLabel);
        f.row("복귀 거점 *", Fields.inputHelp(tpl, "base"), baseLabel);

        f.section("화물");
        Map<String, Object> parcel = Docs.ensureMap(p, "parcel");
        f.number("무게(kg) *", "적재 가능한 로봇을 거르는 데 씁니다", parcel, "weightKg");
        f.choice("크기 등급 *", "적재함 크기 등급", parcel, "size", List.of("S", "M", "L"));
        f.flag("파손 주의", null, parcel, "fragile");
        f.choice("온도 조건", "비우면 상온(ambient)", parcel, "temperature", List.of("", "ambient", "chilled", "frozen"));

        f.section("전달 조건");
        deadlineField = f.dateTime("전달 기한 *", Fields.inputHelp(tpl, "deadline") + "\n주문의 완료 기한(deadline)도 같은 값으로 맞춥니다.", p, "deadline");
        deadlineField.textProperty().addListener((o, a, b) -> Docs.put(doc.root, "deadline", b.strip()));
        f.choice("수령인 인증", Fields.inputHelp(tpl, "handoverMethod"), p, "handoverMethod", List.of("", "pin", "qr"));
        f.integer("수령인 대기(분)", Fields.inputHelp(tpl, "handoverWaitMin"), p, "handoverWaitMin");
        f.integer("최소 배터리(%) *", Fields.inputHelp(tpl, "minBatteryPct"), p, "minBatteryPct");
        f.text("보도 ODD 구역 *", Fields.inputHelp(tpl, "oddZone"), p, "oddZone");
        f.integer("우선순위", "1이 가장 높음 (1~9, 기본 5)", doc.root, "priority");
        refreshForm();
        return f.node();
    }

    @Override
    void refreshForm() {
        pickupLabel.setText(describe(locOrNull(params(), "pickup"), frame()));
        destLabel.setText(describe(locOrNull(params(), "destination"), frame()));
        baseLabel.setText(describe(locOrNull(params(), "base"), frame()));
    }

    @Override
    List<MapView.Item> items() {
        List<MapView.Item> out = new ArrayList<>();
        Map<String, Object> pk = locOrNull(params(), "pickup");
        Map<String, Object> ds = locOrNull(params(), "destination");
        Map<String, Object> bs = locOrNull(params(), "base");
        LatLon a = pk == null ? null : pos(pk), b = ds == null ? null : pos(ds), c = bs == null ? null : pos(bs);
        // 흐름: 거점 → 픽업지 (빈 로봇) → 수령지 (화물) → 거점 (복귀). 실제 경로는 엔진이 보도 지도로 정한다.
        if (c != null && a != null) out.add(new MapView.Line(List.of(c, a), BASE, 2.5, true, true));
        if (a != null && b != null) out.add(new MapView.Line(List.of(a, b), ROBOT, 4, false, true));
        if (b != null && c != null) out.add(new MapView.Line(List.of(b, c), BASE, 2.5, true, true));
        if (bs != null) out.add(marker("base", bs, c, "B", "거점", BASE, MapView.Shape.SQUARE));
        if (pk != null) out.add(marker("pickup", pk, a, "P", "픽업지", PICKUP, MapView.Shape.CIRCLE));
        if (ds != null) out.add(marker("dest", ds, b, "D", "수령지", DEST, MapView.Shape.CIRCLE));
        return out;
    }

    private MapView.Marker marker(String key, Map<String, Object> loc, LatLon at, String label, String caption, Color color, MapView.Shape shape) {
        return new MapView.Marker(key, at, label, caption, color, shape, 11, false, p -> {
            move(loc, p);
            changed();
        }, null, List.of());
    }

    @Override
    String defaultHint() {
        return "선은 흐름만 나타냅니다(실제 보도 경로는 엔진이 정함). 점을 끌어 옮기세요.";
    }
}
