package io.github.saint4723.mission.editor;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

import io.github.saint4723.mission.ai.DraftConverter;
import io.github.saint4723.mission.ai.ScenarioDraft;
import io.github.saint4723.mission.ai.ScenarioGenerator;
import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.NewDocs;

/** 서술을 받아 Claude로 시나리오 초안(노선 + PBV 운행, 또는 배송로봇 배송)을 만든다. */
final class GenerateDialog {
    private static final String EXAMPLE = """
            예) 세종시청에서 출발해 정부세종청사, 세종호수공원, 국립세종도서관을 거쳐 돌아오는 왕복 노선을 만들고,
            평일 오전 7시부터 20분 간격으로 10회, PBV 2대를 투입해줘. 차고지는 세종시청 남쪽 공영주차장.

            예) 나성동 상가의 반찬가게에서 도담동 아파트 정문까지 냉장 반찬 3kg(M 크기)을 오후 6시까지 배송로봇으로 보내줘. QR 인증.""";

    private final Stage dialog = new Stage();
    private final EditorApp app;
    private final DocTab current;

    GenerateDialog(Stage owner, EditorApp app, DocTab current) {
        this.app = app;
        this.current = current;
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("서술로 시나리오 만들기");

        Label intro = new Label("운영 시나리오를 말하듯 적으면 Claude가 노선·운행 주문 또는 배송 주문 초안을 만듭니다. "
                + "실제 장소 이름은 좌표를 추정하니, 만든 뒤 지도에서 위치를 확인하고 옮겨 주세요.");
        intro.setWrapText(true);
        TextArea text = new TextArea();
        text.setPromptText(EXAMPLE);
        text.setWrapText(true);
        text.setPrefRowCount(9);
        CheckBox revise = new CheckBox("열린 시나리오를 바탕으로 고치기" + (current == null ? "" : " (" + current.doc.id() + ")"));
        revise.setDisable(current == null);
        Label state = new Label();
        state.setWrapText(true);
        ProgressIndicator spin = new ProgressIndicator();
        spin.setPrefSize(22, 22);
        spin.setVisible(false);
        Button run = new Button("만들기");
        run.setDefaultButton(true);
        Button close = new Button("닫기");
        close.setCancelButton(true);
        close.setOnAction(e -> dialog.close());
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        HBox buttons = new HBox(8, spin, state, grow, run, close);
        HBox.setHgrow(state, Priority.SOMETIMES);

        run.setOnAction(e -> {
            if (text.getText().isBlank()) {
                state.setText("서술을 적어 주세요.");
                return;
            }
            ScenarioGenerator.Request req = request(text.getText(), revise.isSelected() ? current : null);
            GeoFrame frame = app.settings().frame(req.mapId());
            Task<ScenarioDraft> task = new Task<>() {
                @Override
                protected ScenarioDraft call() throws Exception {
                    try (ScenarioGenerator gen = new ScenarioGenerator(app.settings().apiKey)) {
                        return gen.generate(req);
                    }
                }
            };
            task.setOnSucceeded(ev -> {
                spin.setVisible(false);
                run.setDisable(false);
                ScenarioDraft draft = task.getValue();
                List<DraftConverter.Generated> docs = DraftConverter.convert(draft, app.repo(), frame);
                if (docs.isEmpty()) {
                    state.setText("초안에 만들 문서가 없습니다. 서술을 더 구체적으로 적어 주세요.");
                    return;
                }
                List<EditDoc> open = new ArrayList<>();
                for (DraftConverter.Generated g : docs) open.add(new EditDoc(null, g.doc(), g.header()));
                dialog.close();
                app.openGenerated(open);
                showAssumptions(draft);
            });
            task.setOnFailed(ev -> {
                spin.setVisible(false);
                run.setDisable(false);
                Throwable t = task.getException();
                state.setText(t instanceof ScenarioGenerator.GenerationException ? t.getMessage() : "실패: " + t);
            });
            spin.setVisible(true);
            run.setDisable(true);
            state.setText("Claude가 초안을 만드는 중입니다… (보통 수십 초)");
            Thread th = new Thread(task, "generate");
            th.setDaemon(true);
            th.start();
        });

        VBox box = new VBox(10, intro, text, revise, buttons);
        box.setPadding(new Insets(14));
        VBox.setVgrow(text, Priority.ALWAYS);
        Scene scene = new Scene(box, 720, 440);
        scene.getStylesheets().add(getClass().getResource("style.css").toExternalForm());
        dialog.setScene(scene);
    }

    void show() {
        dialog.show();
    }

    private ScenarioGenerator.Request request(String description, DocTab base) {
        String mapId = base != null ? base.panel.mapId() : app.settings().defaultMapId;
        GeoFrame f = app.settings().frame(mapId);
        List<String> routes = new ArrayList<>();
        for (String id : app.routeIds()) {
            Map<String, Object> r = app.route(id);
            List<String> stops = new ArrayList<>();
            for (Map<String, Object> s : Docs.maps(r, "stops")) stops.add(Docs.str(s, "name"));
            routes.add(id + " (" + Docs.str(r, "metadata", "title") + ": " + String.join("→", stops) + ")");
        }
        String yaml = null;
        if (base != null) {
            yaml = base.doc.yaml();
            // PBV 운행을 고칠 때는 노선도 함께 보낸다
            if (base.doc.kind() == DocKind.PBV_SPEC) {
                Object rid = Docs.get(base.doc.root, "params", "route");
                Map<String, Object> r = rid == null ? null : app.route(rid.toString());
                if (r != null) yaml += "---\n" + io.github.saint4723.mission.core.Yaml11.dump(r, "");
            }
        }
        return new ScenarioGenerator.Request(description, LocalDate.now(NewDocs.KST).toString(), f.mapId(), f.originLat(), f.originLon(),
                app.repo().inputsOf(DocKind.PBV_TEMPLATE), app.repo().inputsOf(DocKind.ROBOT_TEMPLATE), routes, yaml);
    }

    private void showAssumptions(ScenarioDraft d) {
        StringBuilder sb = new StringBuilder(d.summary() == null ? "" : d.summary());
        if (d.assumptions() != null && !d.assumptions().isEmpty()) {
            sb.append("\n\n직접 정하거나 추정한 값 (확인해 주세요):\n");
            for (String a : d.assumptions()) sb.append("• ").append(a).append('\n');
        }
        sb.append("\n새 노선이 있으면 노선을 먼저 저장해야 운행 주문의 검증이 통과합니다.");
        javafx.scene.control.Alert a = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
        a.setTitle("초안을 만들었습니다");
        a.setHeaderText("초안을 만들었습니다 (아직 저장하지 않음)");
        TextArea body = new TextArea(sb.toString());
        body.setEditable(false);
        body.setWrapText(true);
        body.setPrefSize(560, 280);
        a.getDialogPane().setContent(body);
        a.show();
    }
}
