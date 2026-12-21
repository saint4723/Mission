package io.github.saint4723.mission.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javafx.geometry.Point2D;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import io.github.saint4723.mission.core.GeoFrame.LatLon;

/**
 * 웹 메르카토르 타일 지도 위에 마커와 선을 그리는 캔버스.
 * 배경을 끌면 지도가 움직이고, 휠로 확대·축소하며, 끌 수 있는 마커는 끌어서 옮긴다.
 * 클릭 처리기(clickHandler)가 있으면 빈 곳을 누를 때 그 위치를 넘긴다(정류장 추가 등).
 */
final class MapView extends Region {
    enum Shape { CIRCLE, SQUARE, DIAMOND }

    /** 지도에 그릴 것. */
    sealed interface Item permits Marker, Line {}

    record Marker(String key, LatLon pos, String label, String caption, Color fill, Shape shape, double radius,
                  boolean selected, Consumer<LatLon> onDrag, Runnable onClick, List<Action> menu) implements Item {}

    record Line(List<LatLon> points, Color color, double width, boolean dashed, boolean arrows) implements Item {}

    record Action(String label, Runnable run) {}

    private static final int TILE = 256;
    private static final int MIN_ZOOM = 3;
    private static final int MAX_ZOOM = 19;

    private final Canvas canvas = new Canvas();
    private final TileCache tiles;
    private Supplier<List<Item>> layer = List::of;
    private Consumer<LatLon> clickHandler;
    private Runnable onDragEnd = () -> {};
    private boolean showTiles;

    private int zoom = 15;
    private double centerX; // 확대 수준 zoom에서의 세계 픽셀 좌표
    private double centerY;

    private double pressX, pressY, lastX, lastY;
    private boolean moved;
    private Marker dragging;
    private List<Item> drawn = List.of();
    private ContextMenu menu;
    private final Runnable redrawer = this::redraw;

    MapView(TileCache tiles, boolean showTiles) {
        this.tiles = tiles;
        this.showTiles = showTiles;
        getChildren().add(canvas);
        setMinSize(200, 200);
        setStyle("-fx-background-color: #e8e8e8;");
        tiles.addListener(redrawer);
        center(new LatLon(36.4801, 127.2890), 15);

        canvas.addEventHandler(MouseEvent.MOUSE_PRESSED, this::onPress);
        canvas.addEventHandler(MouseEvent.MOUSE_DRAGGED, this::onDrag);
        canvas.addEventHandler(MouseEvent.MOUSE_RELEASED, this::onRelease);
        canvas.addEventHandler(MouseEvent.MOUSE_MOVED, e -> canvas.setCursor(cursorAt(e.getX(), e.getY())));
        canvas.addEventHandler(ScrollEvent.SCROLL, this::onScroll);
    }

    /** 탭을 닫을 때: 타일 알림을 끊는다. */
    void dispose() {
        tiles.removeListener(redrawer);
    }

    void setLayer(Supplier<List<Item>> layer) {
        this.layer = layer;
        redraw();
    }

    void setClickHandler(Consumer<LatLon> h) {
        this.clickHandler = h;
        canvas.setCursor(h == null ? Cursor.DEFAULT : Cursor.CROSSHAIR);
    }

    /** 마커 끌기가 끝났을 때 (폼 갱신 등). */
    void setOnDragEnd(Runnable r) {
        this.onDragEnd = r;
    }

    void setShowTiles(boolean on) {
        showTiles = on;
        redraw();
    }

    // ---- 좌표 변환 -------------------------------------------------------

    private static double worldSize(int z) {
        return TILE * Math.pow(2, z);
    }

    static double[] toWorld(LatLon p, int z) {
        double s = worldSize(z);
        double x = (p.lon() + 180) / 360 * s;
        double lat = Math.toRadians(Math.max(-85.05, Math.min(85.05, p.lat())));
        double y = (1 - Math.log(Math.tan(lat) + 1 / Math.cos(lat)) / Math.PI) / 2 * s;
        return new double[] {x, y};
    }

    static LatLon fromWorld(double x, double y, int z) {
        double s = worldSize(z);
        double lon = x / s * 360 - 180;
        double n = Math.PI - 2 * Math.PI * y / s;
        double lat = Math.toDegrees(Math.atan(Math.sinh(n)));
        return new LatLon(lat, lon);
    }

    private Point2D toScreen(LatLon p) {
        double[] w = toWorld(p, zoom);
        return new Point2D(w[0] - centerX + getWidth() / 2, w[1] - centerY + getHeight() / 2);
    }

    LatLon toLatLon(double sx, double sy) {
        return fromWorld(sx + centerX - getWidth() / 2, sy + centerY - getHeight() / 2, zoom);
    }

    void center(LatLon p, int z) {
        zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
        double[] w = toWorld(p, zoom);
        centerX = w[0];
        centerY = w[1];
        redraw();
    }

    /** 점들이 모두 보이게 맞춘다. */
    void fit(List<LatLon> pts) {
        if (pts.isEmpty()) return;
        if (pts.size() == 1) {
            center(pts.get(0), 16);
            return;
        }
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (LatLon p : pts) {
            minLat = Math.min(minLat, p.lat());
            maxLat = Math.max(maxLat, p.lat());
            minLon = Math.min(minLon, p.lon());
            maxLon = Math.max(maxLon, p.lon());
        }
        double w = Math.max(getWidth(), 400) - 80;
        double h = Math.max(getHeight(), 300) - 80;
        int z = MAX_ZOOM;
        for (; z > MIN_ZOOM; z--) {
            double[] a = toWorld(new LatLon(maxLat, minLon), z);
            double[] b = toWorld(new LatLon(minLat, maxLon), z);
            if (b[0] - a[0] <= w && b[1] - a[1] <= h) break;
        }
        center(new LatLon((minLat + maxLat) / 2, (minLon + maxLon) / 2), Math.min(z, 18));
    }

    // ---- 그리기 ----------------------------------------------------------

    @Override
    protected void layoutChildren() {
        if (canvas.getWidth() != getWidth() || canvas.getHeight() != getHeight()) {
            canvas.setWidth(getWidth());
            canvas.setHeight(getHeight());
            redraw();
        }
    }

    void redraw() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        if (w <= 0 || h <= 0) return;
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Color.web("#eef0ec"));
        g.fillRect(0, 0, w, h);
        if (showTiles) drawTiles(g, w, h);
        else drawGrid(g, w, h);
        drawn = new ArrayList<>(layer.get());
        for (Item it : drawn) if (it instanceof Line l) drawLine(g, l);
        for (Item it : drawn) if (it instanceof Marker m) drawMarker(g, m);
        drawScale(g, w, h);
        if (showTiles) {
            g.setFont(Font.font(10));
            g.setTextAlign(TextAlignment.RIGHT);
            g.setTextBaseline(VPos.BOTTOM);
            g.setFill(Color.color(1, 1, 1, 0.8));
            g.fillRect(w - 170, h - 15, 170, 15);
            g.setFill(Color.web("#333"));
            g.fillText("© OpenStreetMap contributors", w - 4, h - 2);
        }
    }

    private void drawTiles(GraphicsContext g, double w, double h) {
        double left = centerX - w / 2, top = centerY - h / 2;
        int n = 1 << zoom;
        int tx0 = (int) Math.floor(left / TILE), ty0 = (int) Math.floor(top / TILE);
        int tx1 = (int) Math.floor((left + w) / TILE), ty1 = (int) Math.floor((top + h) / TILE);
        for (int ty = ty0; ty <= ty1; ty++) {
            if (ty < 0 || ty >= n) continue;
            for (int tx = tx0; tx <= tx1; tx++) {
                int wx = Math.floorMod(tx, n);
                Image img = tiles.get(zoom, wx, ty);
                double sx = tx * TILE - left, sy = ty * TILE - top;
                if (img != null) g.drawImage(img, sx, sy, TILE, TILE);
                else {
                    g.setStroke(Color.web("#dcdcdc"));
                    g.strokeRect(sx, sy, TILE, TILE);
                }
            }
        }
    }

    private void drawGrid(GraphicsContext g, double w, double h) {
        // 배경 지도를 끈 상태: 100 m 격자
        double mpp = metersPerPixel();
        double step = 100 / mpp;
        while (step < 40) step *= 5;
        g.setStroke(Color.web("#d6d9d2"));
        g.setLineWidth(1);
        double ox = (-centerX + w / 2) % step, oy = (-centerY + h / 2) % step;
        for (double x = ox; x < w; x += step) g.strokeLine(x, 0, x, h);
        for (double y = oy; y < h; y += step) g.strokeLine(0, y, w, y);
    }

    private double metersPerPixel() {
        LatLon c = fromWorld(centerX, centerY, zoom);
        return 156543.03392 * Math.cos(Math.toRadians(c.lat())) / Math.pow(2, zoom);
    }

    private void drawScale(GraphicsContext g, double w, double h) {
        double mpp = metersPerPixel();
        double[] nice = {10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000};
        double m = nice[0];
        for (double v : nice) if (v / mpp <= 120) m = v;
        double px = m / mpp;
        double x = 12, y = h - 14;
        g.setStroke(Color.web("#333"));
        g.setLineWidth(2);
        g.strokeLine(x, y, x + px, y);
        g.strokeLine(x, y - 4, x, y + 1);
        g.strokeLine(x + px, y - 4, x + px, y + 1);
        g.setFont(Font.font(11));
        g.setFill(Color.web("#333"));
        g.setTextAlign(TextAlignment.LEFT);
        g.setTextBaseline(VPos.BOTTOM);
        g.fillText(m >= 1000 ? (m / 1000) + " km" : (int) m + " m", x + 2, y - 4);
    }

    private void drawLine(GraphicsContext g, Line l) {
        if (l.points().size() < 2) return;
        g.setStroke(l.color());
        g.setLineWidth(l.width());
        g.setLineCap(StrokeLineCap.ROUND);
        g.setLineDashes(l.dashed() ? new double[] {8, 6} : null);
        double[] xs = new double[l.points().size()], ys = new double[xs.length];
        for (int i = 0; i < xs.length; i++) {
            Point2D p = toScreen(l.points().get(i));
            xs[i] = p.getX();
            ys[i] = p.getY();
        }
        g.strokePolyline(xs, ys, xs.length);
        g.setLineDashes(null);
        if (l.arrows()) {
            g.setFill(l.color());
            for (int i = 0; i + 1 < xs.length; i++) {
                double dx = xs[i + 1] - xs[i], dy = ys[i + 1] - ys[i];
                double len = Math.hypot(dx, dy);
                if (len < 40) continue;
                double mx = xs[i] + dx * 0.55, my = ys[i] + dy * 0.55, ux = dx / len, uy = dy / len;
                double s = 5 + l.width();
                g.fillPolygon(new double[] {mx + ux * s, mx - ux * s - uy * s * 0.8, mx - ux * s + uy * s * 0.8},
                        new double[] {my + uy * s, my - uy * s + ux * s * 0.8, my - uy * s - ux * s * 0.8}, 3);
            }
        }
    }

    private void drawMarker(GraphicsContext g, Marker m) {
        Point2D p = toScreen(m.pos());
        double r = m.radius() + (m.selected() ? 3 : 0);
        double x = p.getX(), y = p.getY();
        g.setFill(m.fill());
        g.setStroke(m.selected() ? Color.web("#ffb300") : Color.WHITE);
        g.setLineWidth(m.selected() ? 3.5 : 2);
        switch (m.shape()) {
            case CIRCLE -> {
                g.fillOval(x - r, y - r, 2 * r, 2 * r);
                g.strokeOval(x - r, y - r, 2 * r, 2 * r);
            }
            case SQUARE -> {
                g.fillRect(x - r, y - r, 2 * r, 2 * r);
                g.strokeRect(x - r, y - r, 2 * r, 2 * r);
            }
            case DIAMOND -> {
                double[] xs = {x, x + r, x, x - r}, ys = {y - r, y, y + r, y};
                g.fillPolygon(xs, ys, 4);
                g.strokePolygon(xs, ys, 4);
            }
        }
        if (m.label() != null && !m.label().isEmpty()) {
            g.setFill(Color.WHITE);
            g.setFont(Font.font(null, FontWeight.BOLD, Math.max(9, r * 0.95)));
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(m.label(), x, y + 0.5);
        }
        if (m.caption() != null && !m.caption().isEmpty()) {
            g.setFont(Font.font(null, FontWeight.NORMAL, 12));
            g.setTextAlign(TextAlignment.LEFT);
            g.setTextBaseline(VPos.CENTER);
            g.setLineWidth(3);
            g.setStroke(Color.color(1, 1, 1, 0.9));
            g.strokeText(m.caption(), x + r + 4, y);
            g.setFill(Color.web("#222"));
            g.fillText(m.caption(), x + r + 4, y);
        }
    }

    // ---- 마우스 ----------------------------------------------------------

    private Marker hit(double sx, double sy) {
        for (int i = drawn.size() - 1; i >= 0; i--) {
            if (drawn.get(i) instanceof Marker m) {
                Point2D p = toScreen(m.pos());
                if (Math.hypot(p.getX() - sx, p.getY() - sy) <= m.radius() + 5) return m;
            }
        }
        return null;
    }

    private Cursor cursorAt(double x, double y) {
        Marker m = hit(x, y);
        if (m != null && m.onDrag() != null) return Cursor.HAND;
        return clickHandler != null ? Cursor.CROSSHAIR : Cursor.DEFAULT;
    }

    private void onPress(MouseEvent e) {
        if (menu != null) menu.hide();
        pressX = lastX = e.getX();
        pressY = lastY = e.getY();
        moved = false;
        Marker m = hit(e.getX(), e.getY());
        dragging = e.getButton() == MouseButton.PRIMARY && m != null && m.onDrag() != null ? m : null;
        if (e.getButton() == MouseButton.SECONDARY && m != null && !m.menu().isEmpty()) {
            menu = new ContextMenu();
            for (Action a : m.menu()) {
                MenuItem it = new MenuItem(a.label());
                it.setOnAction(ev -> a.run().run());
                menu.getItems().add(it);
            }
            menu.show(canvas, e.getScreenX(), e.getScreenY());
        }
    }

    private void onDrag(MouseEvent e) {
        if (Math.hypot(e.getX() - pressX, e.getY() - pressY) > 3) moved = true;
        if (!moved) return;
        if (dragging != null) {
            dragging.onDrag().accept(toLatLon(e.getX(), e.getY()));
            redraw();
        } else if (e.getButton() == MouseButton.PRIMARY || e.getButton() == MouseButton.MIDDLE) {
            centerX -= e.getX() - lastX;
            centerY -= e.getY() - lastY;
            redraw();
        }
        lastX = e.getX();
        lastY = e.getY();
    }

    private void onRelease(MouseEvent e) {
        if (dragging != null && moved) {
            dragging = null;
            onDragEnd.run();
            return;
        }
        dragging = null;
        if (moved || e.getButton() != MouseButton.PRIMARY) return;
        Marker m = hit(e.getX(), e.getY());
        if (m != null && m.onClick() != null && clickHandler == null) m.onClick().run();
        else if (clickHandler != null) clickHandler.accept(toLatLon(e.getX(), e.getY()));
        else if (m != null && m.onClick() != null) m.onClick().run();
    }

    private void onScroll(ScrollEvent e) {
        if (e.getDeltaY() == 0) return;
        int nz = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom + (e.getDeltaY() > 0 ? 1 : -1)));
        if (nz == zoom) return;
        // 커서 아래 지점이 그대로 있게 확대
        LatLon at = toLatLon(e.getX(), e.getY());
        zoom = nz;
        double[] w = toWorld(at, zoom);
        centerX = w[0] - (e.getX() - getWidth() / 2);
        centerY = w[1] - (e.getY() - getHeight() / 2);
        redraw();
    }

    void zoomBy(int d) {
        LatLon c = fromWorld(centerX, centerY, zoom);
        center(c, zoom + d);
    }
}
