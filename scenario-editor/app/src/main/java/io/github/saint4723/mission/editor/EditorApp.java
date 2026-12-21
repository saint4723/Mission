package io.github.saint4723.mission.editor;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToolBar;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.MissionRepo;
import io.github.saint4723.mission.core.NewDocs;
import io.github.saint4723.mission.core.Yaml11;

/** 메인 창: 왼쪽 파일 목록, 가운데 문서 탭, 위 도구 줄. */
public final class EditorApp extends Application implements EditorContext {
    private final Settings settings = Settings.load();
    private final TileCache tiles = new TileCache(settings.tileUrl);
    private MissionRepo repo;
    private Stage stage;
    private final TabPane tabs = new TabPane();
    private final TreeView<Object> tree = new TreeView<>();
    private final Label status = new Label();
    private final List<javafx.scene.Node> needRepo = new ArrayList<>();

    /** 파일 목록의 항목. */
    private record FileItem(MissionRepo.RepoFile file) {
        @Override
        public String toString() {
            String id = file.doc() == null ? null
                    : file.kind() == DocKind.ROUTE ? Docs.str(file.doc(), "metadata", "title") : Docs.str(file.doc(), "metadata", "id");
            return file.path().getFileName() + (id == null ? "" : "  —  " + id);
        }
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        BorderPane root = new BorderPane();
        root.setTop(toolbar());
        tree.setShowRoot(false);
        tree.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && tree.getSelectionModel().getSelectedItem() != null
                    && tree.getSelectionModel().getSelectedItem().getValue() instanceof FileItem fi) open(fi.file());
        });
        tree.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER && tree.getSelectionModel().getSelectedItem() != null
                    && tree.getSelectionModel().getSelectedItem().getValue() instanceof FileItem fi) open(fi.file());
        });
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        Label empty = new Label("왼쪽 목록에서 파일을 두 번 누르거나, 위에서 새로 만들거나, 「서술로 만들기」를 쓰세요.");
        empty.getStyleClass().add("hint");
        BorderPane center = new BorderPane(tabs);
        tabs.getTabs().addListener((javafx.collections.ListChangeListener<Tab>) c -> center.setCenter(tabs.getTabs().isEmpty() ? empty : tabs));
        center.setCenter(empty);
        SplitPane split = new SplitPane(new VBox(new Label(" 저장소 파일"), tree), center);
        VBox.setVgrow(tree, javafx.scene.layout.Priority.ALWAYS);
        split.setDividerPositions(0.2);
        root.setCenter(split);
        status.getStyleClass().add("status");
        root.setBottom(status);

        Scene scene = new Scene(root, 1440, 900);
        scene.getStylesheets().add(getClass().getResource("style.css").toExternalForm());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN), () -> save(false));
        stage.setScene(scene);
        stage.setTitle("PBV·배송로봇 시나리오 에디터");
        stage.setOnCloseRequest(e -> {
            if (!confirmDiscard(tabs.getTabs().stream().filter(t -> t instanceof DocTab d && d.doc.dirty).count())) e.consume();
        });
        stage.show();

        List<String> args = getParameters().getRaw();
        String start = !args.isEmpty() ? args.get(0) : settings.lastRepo;
        if (start != null && Files.isDirectory(Path.of(start))) openRepo(Path.of(start));
        else updateRepoState();
        // 그 뒤의 인자는 바로 열 파일 (저장소 폴더 기준 상대 경로도 됨)
        if (repo != null) for (String a : args.subList(Math.min(1, args.size()), args.size())) {
            Path p = repo.root().resolve(a).normalize();
            repo.files().stream().filter(f -> f.path().equals(p)).findFirst().ifPresent(this::open);
        }
    }

    private ToolBar toolbar() {
        Button openRepo = new Button("저장소 폴더 열기");
        openRepo.setOnAction(e -> chooseRepo());
        Button newRoute = new Button("새 노선");
        newRoute.setOnAction(e -> newDoc(DocKind.ROUTE));
        Button newPbv = new Button("새 PBV 운행");
        newPbv.setOnAction(e -> newDoc(DocKind.PBV_SPEC));
        Button newRobot = new Button("새 배송로봇 배송");
        newRobot.setOnAction(e -> newDoc(DocKind.ROBOT_SPEC));
        Button save = new Button("저장");
        save.setOnAction(e -> save(false));
        Button saveAs = new Button("다른 이름으로 저장");
        saveAs.setOnAction(e -> save(true));
        Button generate = new Button("✨ 서술로 만들기");
        generate.getStyleClass().add("accent");
        generate.setOnAction(e -> new GenerateDialog(stage, this, current()).show());
        Button prefs = new Button("설정");
        prefs.setOnAction(e -> {
            if (new SettingsDialog(stage, settings).showAndWait()) {
                tiles.setUrl(settings.tileUrl);
                for (Tab t : tabs.getTabs()) if (t instanceof DocTab d) {
                    d.map.setShowTiles(settings.showTiles);
                    d.refresh(this);
                }
            }
        });
        needRepo.addAll(List.of(newRoute, newPbv, newRobot, save, saveAs, generate));
        return new ToolBar(openRepo, new Separator(), newRoute, newPbv, newRobot, new Separator(), save, saveAs,
                new Separator(), generate, new Separator(), prefs);
    }

    // ---- 저장소 --------------------------------------------------------------

    private void chooseRepo() {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle("임무 정의 저장소(Mission) 폴더 고르기");
        if (repo != null) dc.setInitialDirectory(repo.root().toFile());
        File dir = dc.showDialog(stage);
        if (dir != null) openRepo(dir.toPath());
    }

    private void openRepo(Path dir) {
        try {
            repo = MissionRepo.open(dir);
            settings.lastRepo = repo.root().toString();
            settings.save();
            rebuildTree();
            status.setText("저장소: " + repo.root() + "   노선 " + repo.routes().size() + "개, 템플릿 " + repo.templates().size() + "개");
        } catch (IOException e) {
            error("저장소를 열 수 없습니다", e.getMessage());
        }
        updateRepoState();
    }

    private void updateRepoState() {
        needRepo.forEach(n -> n.setDisable(repo == null));
        if (repo == null) status.setText("「저장소 폴더 열기」로 Mission 저장소 폴더를 고르세요 (spec/schema/가 있는 폴더).");
    }

    private void rebuildTree() {
        TreeItem<Object> root = new TreeItem<>("root");
        for (DocKind k : List.of(DocKind.ROUTE, DocKind.PBV_SPEC, DocKind.ROBOT_SPEC)) {
            TreeItem<Object> group = new TreeItem<>(k.label);
            group.setExpanded(true);
            for (MissionRepo.RepoFile f : repo.files()) if (f.kind() == k) group.getChildren().add(new TreeItem<>(new FileItem(f)));
            root.getChildren().add(group);
        }
        tree.setRoot(root);
    }

    // ---- 문서 열기·만들기·저장 ------------------------------------------------------

    private DocTab current() {
        return tabs.getSelectionModel().getSelectedItem() instanceof DocTab d ? d : null;
    }

    private void open(MissionRepo.RepoFile f) {
        for (Tab t : tabs.getTabs()) {
            if (t instanceof DocTab d && f.path().equals(d.doc.path)) {
                tabs.getSelectionModel().select(t);
                return;
            }
        }
        if (f.doc() == null) {
            error("파일을 읽을 수 없습니다", f.error());
            return;
        }
        addTab(new EditDoc(f.path(), Yaml11.deepCopy(f.doc()), Yaml11.header(f.text())));
    }

    void addTab(EditDoc doc) {
        try {
            DocTab tab = new DocTab(this, doc, tiles);
            tab.setOnCloseRequest(e -> {
                if (doc.dirty && !confirmDiscard(1)) e.consume();
            });
            tabs.getTabs().add(tab);
            tabs.getSelectionModel().select(tab);
        } catch (IllegalArgumentException e) {
            error("열 수 없습니다", e.getMessage());
        }
    }

    private void newDoc(DocKind kind) {
        String stamp = java.time.LocalDate.now(NewDocs.KST).toString().replace("-", "");
        Map<String, Object> d = switch (kind) {
            case ROUTE -> NewDocs.route(uniqueRouteId());
            case PBV_SPEC -> NewDocs.pbvSpec("PBV-" + stamp + "-01", latestVersion(DocKind.PBV_TEMPLATE),
                    repo.routes().isEmpty() ? null : repo.routes().keySet().iterator().next());
            case ROBOT_SPEC -> NewDocs.robotSpec("ORD-" + stamp + "-01", latestVersion(DocKind.ROBOT_TEMPLATE));
            default -> throw new IllegalArgumentException();
        };
        EditDoc doc = new EditDoc(null, d, "# " + kind.label + " (시나리오 에디터로 작성)\n");
        doc.dirty = true;
        addTab(doc);
    }

    private String uniqueRouteId() {
        for (int i = 1; ; i++) {
            String id = String.format("route-%02d", i);
            if (route(id) == null) return id;
        }
    }

    private String latestVersion(String template) {
        Map<String, Object> t = repo.latestTemplate(template);
        return t == null ? "0.1.0" : Docs.str(t, "metadata", "version");
    }

    private void save(boolean as) {
        DocTab tab = current();
        if (tab == null || repo == null) return;
        EditDoc doc = tab.doc;
        Path target = doc.path;
        if (as || target == null) {
            Path suggest = repo.suggestPath(doc.kind(), doc.root);
            FileChooser fc = new FileChooser();
            fc.setTitle("저장");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("YAML", "*.yaml", "*.yml"));
            fc.setInitialDirectory(suggest.getParent().toFile().isDirectory() ? suggest.getParent().toFile() : repo.root().toFile());
            fc.setInitialFileName(suggest.getFileName().toString());
            File f = fc.showSaveDialog(stage);
            if (f == null) return;
            target = f.toPath();
        }
        try {
            repo.save(target, doc.yaml());
            doc.path = target;
            doc.dirty = false;
            rebuildTree();
            for (Tab t : tabs.getTabs()) if (t instanceof DocTab d) {
                d.panel.repoReloaded();
                d.refresh(this);
            }
            int n = new io.github.saint4723.mission.core.DocChecker(repo).check(doc.root).size();
            status.setText("저장했습니다: " + repo.root().relativize(target.toAbsolutePath()) + (n == 0 ? "  (검증 통과)" : "  (검증 문제 " + n + "개)"));
        } catch (IOException | IllegalArgumentException e) {
            error("저장하지 못했습니다", e.getMessage());
        }
    }

    private boolean confirmDiscard(long count) {
        if (count == 0) return true;
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, "저장하지 않은 변경 " + count + "건을 버릴까요?", ButtonType.YES, ButtonType.NO);
        a.setHeaderText(null);
        a.initOwner(stage);
        Optional<ButtonType> r = a.showAndWait();
        return r.isPresent() && r.get() == ButtonType.YES;
    }

    void error(String title, String message) {
        Alert a = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
        a.setHeaderText(title);
        a.initOwner(stage);
        a.showAndWait();
    }

    // ---- EditorContext --------------------------------------------------------------

    @Override
    public Settings settings() {
        return settings;
    }

    @Override
    public MissionRepo repo() {
        return repo;
    }

    @Override
    @SuppressWarnings("unchecked")
    public GeoFrame frameFor(String mapId, Map<String, Object> docRoot) {
        String id = mapId == null || mapId.isBlank() ? settings.defaultMapId : mapId;
        if (!settings.hasOrigin(id)) {
            // 위경도가 함께 적힌 위치가 있으면 그것으로 원점을 구해 기억한다
            GeoFrame found = findSample(id, docRoot);
            if (found != null) {
                settings.origins.put(id, new double[] {found.originLat(), found.originLon()});
                settings.save();
            }
        }
        return settings.frame(id);
    }

    @SuppressWarnings("unchecked")
    private static GeoFrame findSample(String mapId, Object node) {
        if (node instanceof Map<?, ?> m) {
            if (mapId.equals(m.get("mapId")) && m.get("lat") instanceof Number lat && m.get("lon") instanceof Number lon
                    && m.get("x") instanceof Number x && m.get("y") instanceof Number y) {
                return GeoFrame.fromSample(mapId, x.doubleValue(), y.doubleValue(), lat.doubleValue(), lon.doubleValue());
            }
            for (Object v : m.values()) {
                GeoFrame g = findSample(mapId, v);
                if (g != null) return g;
            }
        } else if (node instanceof List<?> l) {
            for (Object v : l) {
                GeoFrame g = findSample(mapId, v);
                if (g != null) return g;
            }
        }
        return null;
    }

    @Override
    public Map<String, Object> route(String id) {
        for (Tab t : tabs.getTabs()) {
            if (t instanceof DocTab d && d.doc.kind() == DocKind.ROUTE && id.equals(Docs.str(d.doc.root, "metadata", "id"))) return d.doc.root;
        }
        return repo == null ? null : repo.routes().get(id);
    }

    @Override
    public List<String> routeIds() {
        TreeSet<String> ids = new TreeSet<>(repo == null ? List.of() : repo.routes().keySet());
        for (Tab t : tabs.getTabs()) {
            if (t instanceof DocTab d && d.doc.kind() == DocKind.ROUTE) {
                String id = Docs.str(d.doc.root, "metadata", "id");
                if (id != null && !id.isBlank()) ids.add(id);
            }
        }
        return new ArrayList<>(ids);
    }

    @Override
    public void docChanged(DocPanel panel) {
        for (Tab t : tabs.getTabs()) {
            if (t instanceof DocTab d) {
                if (d.panel == panel) d.refresh(this);
                else if (panel.doc.kind() == DocKind.ROUTE && d.doc.kind() == DocKind.PBV_SPEC) d.map.redraw(); // 노선을 고치면 그 노선을 쓰는 운행 지도도
            }
        }
    }

    /** 생성 결과 문서들을 탭으로 연다. */
    void openGenerated(List<EditDoc> docs) {
        for (EditDoc d : docs) {
            d.dirty = true;
            addTab(d);
        }
        Platform.runLater(() -> {
            for (Tab t : tabs.getTabs()) if (t instanceof DocTab d) d.panel.repoReloaded();
        });
    }
}
