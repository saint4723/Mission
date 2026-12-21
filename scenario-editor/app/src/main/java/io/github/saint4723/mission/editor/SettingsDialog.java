package io.github.saint4723.mission.editor;

import java.util.Optional;

import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.stage.Stage;

/** 설정: Claude API 키, 기본 지도와 원점, 배경 지도. */
final class SettingsDialog {
    private final Dialog<ButtonType> dialog = new Dialog<>();
    private final Settings s;
    private final PasswordField apiKey = new PasswordField();
    private final TextField mapId = new TextField();
    private final TextField lat = new TextField();
    private final TextField lon = new TextField();
    private final TextField tileUrl = new TextField();
    private final CheckBox showTiles = new CheckBox("배경 지도 보기 (끄면 격자)");
    private final CheckBox writeLatLon = new CheckBox("지도에서 찍은 위치에 위경도(lat, lon)도 함께 쓰기");

    SettingsDialog(Stage owner, Settings s) {
        this.s = s;
        dialog.initOwner(owner);
        dialog.setTitle("설정");
        dialog.setHeaderText(null);
        apiKey.setText(s.apiKey);
        apiKey.setPromptText("비우면 ANTHROPIC_API_KEY 환경 변수나 `ant auth login` 로그인을 씁니다");
        mapId.setText(s.defaultMapId);
        double[] o = s.origins.getOrDefault(s.defaultMapId, Settings.DEFAULT_ORIGIN);
        lat.setText(Double.toString(o[0]));
        lon.setText(Double.toString(o[1]));
        tileUrl.setText(s.tileUrl);
        showTiles.setSelected(s.showTiles);
        writeLatLon.setSelected(s.writeLatLon);

        GridPane g = new GridPane();
        g.setHgap(8);
        g.setVgap(8);
        int r = 0;
        g.addRow(r++, new Label("Claude API 키"), apiKey);
        Label keyNote = new Label("키는 이 컴퓨터의 ~/.mission-scenario-editor/settings.json에 평문으로 저장됩니다.");
        keyNote.getStyleClass().add("hint");
        g.add(keyNote, 1, r++);
        g.addRow(r++, new Label("기본 지도 id"), mapId);
        g.addRow(r++, new Label("원점 위도"), lat);
        g.addRow(r++, new Label("원점 경도"), lon);
        Label originNote = new Label("지도 좌표 x=0, y=0 인 지점의 위경도. x는 동쪽, y는 북쪽 (미터).");
        originNote.getStyleClass().add("hint");
        g.add(originNote, 1, r++);
        g.addRow(r++, new Label("배경 지도 주소"), tileUrl);
        g.add(showTiles, 1, r++);
        g.add(writeLatLon, 1, r++);
        apiKey.setPrefColumnCount(40);
        dialog.getDialogPane().setContent(g);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
    }

    /** 확인을 누르면 설정을 저장하고 true. */
    boolean showAndWait() {
        Optional<ButtonType> r = dialog.showAndWait();
        if (r.isEmpty() || r.get() != ButtonType.OK) return false;
        s.apiKey = apiKey.getText().strip();
        s.defaultMapId = mapId.getText().isBlank() ? "demo-map" : mapId.getText().strip();
        try {
            s.origins.put(s.defaultMapId, new double[] {Double.parseDouble(lat.getText().strip()), Double.parseDouble(lon.getText().strip())});
        } catch (NumberFormatException e) {
            // 숫자가 아니면 원점은 그대로 둔다
        }
        s.tileUrl = tileUrl.getText().isBlank() ? Settings.OSM_TILES : tileUrl.getText().strip();
        s.showTiles = showTiles.isSelected();
        s.writeLatLon = writeLatLon.isSelected();
        s.save();
        return true;
    }
}
