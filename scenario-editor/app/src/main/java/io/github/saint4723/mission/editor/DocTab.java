package io.github.saint4723.mission.editor;

import java.util.List;

import javafx.geometry.Orientation;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import io.github.saint4723.mission.core.Issue;

/** 문서 하나의 탭: 지도 + 폼, 아래에 검증·YAML. */
final class DocTab extends Tab {
    final EditDoc doc;
    final DocPanel panel;
    final MapView map;
    private final ListView<Issue> issues = new ListView<>();
    private final Tab issuesTab = new Tab();
    private final TextArea yaml = new TextArea();

    DocTab(EditorContext ctx, EditDoc doc, TileCache tiles) {
        this.doc = doc;
        this.map = new MapView(tiles, ctx.settings().showTiles);
        this.panel = switch (doc.kind()) {
            case ROUTE -> new RoutePanel(ctx, doc, map);
            case PBV_SPEC -> new PbvPanel(ctx, doc, map);
            case ROBOT_SPEC -> new RobotPanel(ctx, doc, map);
            default -> throw new IllegalArgumentException("이 에디터가 다루지 않는 문서: " + doc.kind().label);
        };
        map.setLayer(panel::items);
        map.setOnDragEnd(panel::refreshForm);

        VBox left = new VBox(panel.toolbar(), map);
        VBox.setVgrow(map, Priority.ALWAYS);
        ScrollPane form = new ScrollPane(panel.form());
        form.setFitToWidth(true);
        form.getStyleClass().add("form");
        SplitPane top = new SplitPane(left, form);
        top.setDividerPositions(0.62);

        issues.setPlaceholder(new Label("문제 없음"));
        issuesTab.setContent(issues);
        yaml.setEditable(false);
        yaml.getStyleClass().add("yaml");
        Tab yamlTab = new Tab("YAML (저장될 내용)", yaml);
        TabPane bottom = new TabPane();
        bottom.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        bottom.getTabs().add(issuesTab);
        bottom.getTabs().addAll(panel.extraTabs());
        bottom.getTabs().add(yamlTab);
        
        SplitPane all = new SplitPane(top, bottom);
        all.setOrientation(Orientation.VERTICAL);
        all.setDividerPositions(0.8);
        setContent(new BorderPane(all));
        setOnClosed(e -> map.dispose());
        refresh(ctx);
        // 지도 크기가 정해진 뒤에 한 번 전체 보기
        javafx.beans.value.ChangeListener<Number> fitOnce = new javafx.beans.value.ChangeListener<>() {
            @Override
            public void changed(javafx.beans.value.ObservableValue<? extends Number> o, Number a, Number b) {
                if (map.getWidth() > 50 && map.getHeight() > 50) {
                    map.widthProperty().removeListener(this);
                    map.heightProperty().removeListener(this);
                    javafx.application.Platform.runLater(panel::fitAll);
                }
            }
        };
        map.widthProperty().addListener(fitOnce);
        map.heightProperty().addListener(fitOnce);
    }

    /** 지도·검증·YAML·제목을 다시 그린다. */
    void refresh(EditorContext ctx) {
        map.redraw();
        List<Issue> list = new io.github.saint4723.mission.core.DocChecker(ctx.repo()).check(doc.root);
        issues.getItems().setAll(list);
        issuesTab.setText(list.isEmpty() ? "검증 ✓" : "검증 (" + list.size() + ")");
        issuesTab.getStyleClass().removeAll("has-issues");
        if (!list.isEmpty()) issuesTab.getStyleClass().add("has-issues");
        double scroll = yaml.getScrollTop();
        yaml.setText(doc.yaml());
        yaml.setScrollTop(scroll);
        setText(doc.title());
    }
}
