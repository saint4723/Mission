package io.github.saint4723.mobilityops.road;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import io.github.saint4723.mission.core.GeoFrame;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 길망(road-network/*.json, tools/road_network.py로 만든다). PBV는 차도로, 배송로봇은 보도로 가장 빨리 가는 길을 찾는다.
 * 목적지마다 모든 갈림길에서 그곳까지 걸리는 시간을 한 번 구해 두므로, 움직이는 차량의 남은 시간을 매초 물어도 빠르다.
 */
public final class RoadNetwork {
    public enum Mode { CAR, WALK }

    /** 지나는 점들과, 점 사이마다 낼 수 있는 속도(km/h) */
    public record Route(double[] x, double[] y, double[] kph) {
        public double metres() {
            double m = 0;
            for (int i = 0; i < kph.length; i++) m += length(i);
            return m;
        }

        /** 제한 속도를 꽉 채워 달릴 때의 시간(초) */
        public double seconds() {
            double s = 0;
            for (int i = 0; i < kph.length; i++) s += length(i) / kph[i] * 3.6;
            return s;
        }

        public double length(int i) {
            return Math.hypot(x[i + 1] - x[i], y[i + 1] - y[i]);
        }
    }

    /** 길까지 이보다 멀면 길을 쓰지 않고 직선으로 간다 (m) */
    static final double FAR = 300;
    /** 이보다 가까운 곳은 길을 거치지 않고 바로 간다 */
    private static final double NEAR = 30;
    /** 가장 가까운 길에서 이만큼 더 먼 길까지 드나들 수 있다고 본다. 건너편 차로에 붙어 서는 정류장 때문이다 */
    private static final double REACH = 30;
    /** 길 위에 있으면 다른 길로 건너뛰지 않는다 */
    private static final double ON_ROAD = 0.5;
    private static final double CELL = 100;
    /**
     * 기억해 둘 목적지 수. 세종 길망에서 하나에 약 110KB이다. 매초 묻는 목적지가 이보다 많으면 기억한 것이 쓰기 전에 밀려나 매번 새로 구하므로,
     * 진행 중 요청의 상한(mobility.request.max-open)의 네 배로 둔다. 요청마다 출발지와 목적지를 차량의 속도와 지도에 그리는 속도로 따로 구한다.
     */
    private static final int TREES = 2000;

    private static final class Edge {
        int from, to;
        double ahead, back; // 차도의 방향별 제한 속도. 0이면 갈 수 없다
        boolean walk;
        double[] x, y, along; // along은 시작 점부터의 거리

        double length() {
            return along[along.length - 1];
        }

        /** 시작 점에서 길을 따라 d만큼 간 곳 */
        double[] at(double d) {
            int i = 1;
            while (i < along.length - 1 && along[i] < d) i++;
            double size = along[i] - along[i - 1], k = size == 0 ? 0 : (d - along[i - 1]) / size;
            return new double[] {x[i - 1] + (x[i] - x[i - 1]) * k, y[i - 1] + (y[i] - y[i - 1]) * k};
        }

        /** 이 방향으로 갈 수 있는 속도. 갈 수 없으면 0 */
        double kph(Mode m, double cap, boolean forward) {
            if (m == Mode.WALK) return walk ? cap : 0;
            return Math.min(cap, forward ? ahead : back);
        }
    }

    /** 어떤 곳에서 길 위의 한 점까지 */
    private record Access(int edge, double along, double off, double x, double y) {}

    private record Key(Mode mode, double x, double y, double cap) {}

    /** 갈림길마다 목적지까지의 시간과 다음에 탈 길. next는 (길 번호*2 + 정방향이면 1), 여기서 목적지로 빠지면 음수로 -(access+1) */
    private record Tree(List<Access> gates, double[] sec, int[] next) {}

    private final Edge[] edges;
    private final int[][] byNode;
    private final Map<Long, int[]> cells = new LinkedHashMap<>();
    private final Map<Key, Tree> trees = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Tree> e) {
            return size() > TREES;
        }
    };

    private RoadNetwork(List<Edge> list, int nodes) {
        edges = list.toArray(Edge[]::new);
        int[] degree = new int[nodes];
        for (Edge e : edges) {
            degree[e.from]++;
            if (e.to != e.from) degree[e.to]++;
        }
        byNode = new int[nodes][];
        for (int i = 0; i < nodes; i++) byNode[i] = new int[degree[i]];
        Map<Long, BitSet> grid = new LinkedHashMap<>();
        for (int i = 0; i < edges.length; i++) {
            Edge e = edges[i];
            byNode[e.from][--degree[e.from]] = i;
            if (e.to != e.from) byNode[e.to][--degree[e.to]] = i;
            for (int k = 1; k < e.x.length; k++) {
                for (int cx = cell(Math.min(e.x[k - 1], e.x[k])); cx <= cell(Math.max(e.x[k - 1], e.x[k])); cx++) {
                    for (int cy = cell(Math.min(e.y[k - 1], e.y[k])); cy <= cell(Math.max(e.y[k - 1], e.y[k])); cy++) grid.computeIfAbsent(key(cx, cy), c -> new BitSet()).set(i);
                }
            }
        }
        grid.forEach((c, set) -> cells.put(c, set.stream().toArray()));
    }

    /** 길망 파일을 읽어 지도 좌표로 바꾼다. */
    public static RoadNetwork load(Path file, GeoFrame frame) throws IOException {
        JsonNode root;
        try (InputStream in = Files.newInputStream(file)) {
            root = JsonMapper.shared().readTree(in);
        }
        List<Edge> list = new ArrayList<>();
        int nodes = 0;
        for (JsonNode r : root.path("edges")) {
            Edge e = new Edge();
            e.from = r.get(0).asInt();
            e.to = r.get(1).asInt();
            e.ahead = r.get(2).asDouble();
            e.back = r.get(3).asDouble();
            e.walk = r.get(4).asInt() == 1;
            JsonNode p = r.get(5);
            int n = p.size() / 2;
            e.x = new double[n];
            e.y = new double[n];
            e.along = new double[n];
            long lat = 0, lon = 0;
            for (int i = 0; i < n; i++) {
                double[] xy = frame.toXY((lat += p.get(2 * i).asLong()) / 1e6, (lon += p.get(2 * i + 1).asLong()) / 1e6);
                e.x[i] = xy[0];
                e.y[i] = xy[1];
                if (i > 0) e.along[i] = e.along[i - 1] + Math.hypot(e.x[i] - e.x[i - 1], e.y[i] - e.y[i - 1]);
            }
            nodes = Math.max(nodes, Math.max(e.from, e.to) + 1);
            list.add(e);
        }
        if (list.isEmpty()) throw new IOException("edges가 비어 있음");
        return new RoadNetwork(list, nodes);
    }

    /** 이 모드로 다닐 수 있는 가장 가까운 길까지의 거리(m). FAR 안에 없으면 무한대 */
    public double offRoad(Mode m, double x, double y) {
        return access(m, x, y).stream().mapToDouble(Access::off).min().orElse(Double.POSITIVE_INFINITY);
    }

    /** 승객이 타고 내리게 설 수 있는 길의 제한 속도. 이보다 빠른 도로에는 세우지 않는다 (km/h) */
    private static final double STOP_KPH = 60;
    /** 갈림길에서 이만큼 떨어진 곳에 세운다 (m) */
    private static final double CORNER = 15;
    private static final double SAMPLE = 20;

    /** (x, y)에서 직선으로 radius 안에 있는, 차량이 설 만한 차도 위의 자리들. 가까운 순서이다 */
    public List<double[]> curbs(double x, double y, double radius) {
        List<double[]> out = new ArrayList<>();
        for (Access a : around(Mode.CAR, x, y, (int) Math.ceil(radius / CELL))) {
            Edge e = edges[a.edge()];
            if (a.off() > radius || Math.max(e.ahead, e.back) > STOP_KPH || e.length() < 2 * CORNER) continue;
            double near = Math.clamp(a.along(), CORNER, e.length() - CORNER);
            for (int k = (int) Math.ceil((CORNER - near) / SAMPLE); near + k * SAMPLE <= e.length() - CORNER; k++) {
                double[] at = e.at(near + k * SAMPLE);
                if (Math.hypot(at[0] - x, at[1] - y) <= radius) out.add(at);
            }
        }
        out.sort(Comparator.comparingDouble(p -> Math.hypot(p[0] - x, p[1] - y)));
        return out;
    }

    /** (x, y)에서 (tx, ty)로 가는 길. 어느 한쪽이라도 길에서 멀면 null */
    public Route route(Mode m, double cap, double x, double y, double tx, double ty) {
        if (Math.hypot(tx - x, ty - y) <= NEAR) return straight(cap, x, y, tx, ty);
        Way w = way(m, cap, x, y, tx, ty);
        return w == null ? null : trace(w, m, cap, x, y, tx, ty);
    }

    /** 제한 속도를 꽉 채워 달릴 때 걸리는 시간(초). route의 seconds와 같지만 지나는 점들을 만들지 않아 빠르다. 길이 없으면 NaN */
    public double seconds(Mode m, double cap, double x, double y, double tx, double ty) {
        if (Math.hypot(tx - x, ty - y) <= NEAR) return straight(cap, x, y, tx, ty).seconds();
        Way w = way(m, cap, x, y, tx, ty);
        return w == null ? Double.NaN : w.cost() * 3.6;
    }

    /** 가장 빠른 길의 첫 길과 방향. direct는 갈림길까지 가지 않고 빠지는 곳 */
    private record Way(Tree tree, Access from, boolean forward, Access direct, double cost) {}

    private Way way(Mode m, double cap, double x, double y, double tx, double ty) {
        Tree t = tree(m, tx, ty, cap);
        if (t.gates().isEmpty()) return null;
        double best = Double.POSITIVE_INFINITY;
        Access from = null, direct = null;
        boolean forward = false;
        for (Access a : access(m, x, y)) {
            Edge e = edges[a.edge()];
            double off = a.off() / cap;
            for (boolean f : new boolean[] {true, false}) {
                double v = e.kph(m, cap, f);
                if (v <= 0) continue;
                double c = off + (f ? e.length() - a.along() : a.along()) / v + t.sec()[f ? e.to : e.from];
                if (c < best) {
                    best = c;
                    from = a;
                    forward = f;
                    direct = null;
                }
                for (Access g : t.gates()) { // 목적지가 같은 길 위에 있으면 갈림길까지 가지 않는다
                    if (g.edge() != a.edge() || (f ? g.along() < a.along() : g.along() > a.along())) continue;
                    c = off + Math.abs(g.along() - a.along()) / v + g.off() / cap;
                    if (c < best) {
                        best = c;
                        from = a;
                        forward = f;
                        direct = g;
                    }
                }
            }
        }
        return from == null || best == Double.POSITIVE_INFINITY ? null : new Way(t, from, forward, direct, best);
    }

    private Route trace(Way w, Mode m, double cap, double x, double y, double tx, double ty) {
        Tree t = w.tree();
        Access from = w.from(), direct = w.direct();
        boolean forward = w.forward();
        Trace out = new Trace(x, y);
        out.to(from.x(), from.y(), cap);
        Edge e = edges[from.edge()];
        Access end = direct;
        if (direct != null) {
            out.follow(e, from.along(), direct.along(), e.kph(m, cap, forward));
        } else {
            out.follow(e, from.along(), forward ? e.length() : 0, e.kph(m, cap, forward));
            int node = forward ? e.to : e.from;
            while (end == null) {
                int n = t.next()[node];
                boolean leave = n < 0;
                Access g = leave ? t.gates().get((-n - 1) / 2) : null;
                boolean f = leave ? (-n - 1) % 2 == 1 : n % 2 == 1;
                Edge s = edges[leave ? g.edge() : n / 2];
                out.follow(s, f ? 0 : s.length(), leave ? g.along() : f ? s.length() : 0, s.kph(m, cap, f));
                if (leave) end = g;
                else node = f ? s.to : s.from;
            }
        }
        out.to(end.x(), end.y(), cap);
        out.to(tx, ty, cap);
        return out.route();
    }

    public static Route straight(double kph, double x, double y, double tx, double ty) {
        return new Route(new double[] {x, tx}, new double[] {y, ty}, new double[] {kph});
    }

    private static final class Trace {
        final List<double[]> points = new ArrayList<>();
        final List<Double> kph = new ArrayList<>();

        Trace(double x, double y) {
            points.add(new double[] {x, y});
        }

        void to(double x, double y, double v) {
            double[] last = points.getLast();
            if (Math.hypot(x - last[0], y - last[1]) < 1e-6) return;
            points.add(new double[] {x, y});
            kph.add(v);
        }

        /** 길을 따라 a에서 b까지. b가 작으면 거꾸로 간다 */
        void follow(Edge e, double a, double b, double v) {
            int n = e.along.length;
            for (int k = 0; k < n; k++) {
                int i = a <= b ? k : n - 1 - k;
                if (e.along[i] > Math.min(a, b) && e.along[i] < Math.max(a, b)) to(e.x[i], e.y[i], v);
            }
            double[] end = e.at(b);
            to(end[0], end[1], v);
        }

        Route route() {
            if (points.size() == 1) to(points.getFirst()[0] + 1e-3, points.getFirst()[1], 1);
            return new Route(points.stream().mapToDouble(p -> p[0]).toArray(), points.stream().mapToDouble(p -> p[1]).toArray(), kph.stream().mapToDouble(Double::doubleValue).toArray());
        }
    }

    // ---------- 목적지까지의 시간 ----------

    /** 여러 스레드가 서로 다른 목적지를 함께 구할 수 있도록, 구하는 동안에는 잠그지 않는다 */
    private Tree tree(Mode m, double x, double y, double cap) {
        Key k = new Key(m, x, y, cap);
        synchronized (trees) {
            Tree t = trees.get(k);
            if (t != null) return t;
        }
        Tree t = grow(m, x, y, cap);
        synchronized (trees) {
            trees.put(k, t);
        }
        return t;
    }

    /** 목적지에서 거꾸로 퍼져 나간다 (Dijkstra). 시간의 단위는 m / (km/h)이다 */
    private Tree grow(Mode m, double x, double y, double cap) {
        List<Access> gates = access(m, x, y);
        double[] sec = new double[byNode.length];
        int[] next = new int[byNode.length];
        Arrays.fill(sec, Double.POSITIVE_INFINITY);
        PriorityQueue<double[]> open = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        for (int i = 0; i < gates.size(); i++) {
            Access g = gates.get(i);
            Edge e = edges[g.edge()];
            for (int f = 0; f < 2; f++) {
                double v = e.kph(m, cap, f == 1);
                if (v <= 0) continue;
                int node = f == 1 ? e.from : e.to;
                double c = g.off() / cap + (f == 1 ? g.along() : e.length() - g.along()) / v;
                if (c >= sec[node]) continue;
                sec[node] = c;
                next[node] = -(2 * i + f + 1);
                open.add(new double[] {c, node});
            }
        }
        while (!open.isEmpty()) {
            double[] top = open.poll();
            int node = (int) top[1];
            if (top[0] > sec[node]) continue;
            for (int i : byNode[node]) {
                Edge e = edges[i];
                for (int f = 0; f < 2; f++) { // f=1이면 e를 정방향으로 지나 node에 닿는다
                    if ((f == 1 ? e.to : e.from) != node) continue;
                    double v = e.kph(m, cap, f == 1);
                    int from = f == 1 ? e.from : e.to;
                    if (v <= 0 || top[0] + e.length() / v >= sec[from]) continue;
                    sec[from] = top[0] + e.length() / v;
                    next[from] = 2 * i + f;
                    open.add(new double[] {sec[from], from});
                }
            }
        }
        return new Tree(gates, sec, next);
    }

    // ---------- 가까운 길 찾기 ----------

    /** 이곳에서 드나들 수 있는 길들 */
    private List<Access> access(Mode m, double x, double y) {
        List<Access> near = around(m, x, y, 1);
        double min = near.stream().mapToDouble(Access::off).min().orElse(Double.POSITIVE_INFINITY);
        if (min + REACH > CELL) {
            near = around(m, x, y, (int) Math.ceil((FAR + REACH) / CELL));
            min = near.stream().mapToDouble(Access::off).min().orElse(Double.POSITIVE_INFINITY);
        }
        if (min > FAR) return List.of();
        double limit = min < ON_ROAD ? min + ON_ROAD : min + REACH;
        return near.stream().filter(a -> a.off() <= limit).toList();
    }

    private List<Access> around(Mode m, double x, double y, int rings) {
        BitSet seen = new BitSet();
        List<Access> out = new ArrayList<>();
        for (int cx = cell(x) - rings; cx <= cell(x) + rings; cx++) {
            for (int cy = cell(y) - rings; cy <= cell(y) + rings; cy++) {
                for (int i : cells.getOrDefault(key(cx, cy), new int[0])) {
                    if (seen.get(i)) continue;
                    seen.set(i);
                    Edge e = edges[i];
                    if (m == Mode.WALK ? e.walk : e.ahead > 0 || e.back > 0) out.add(nearest(i, e, x, y));
                }
            }
        }
        return out;
    }

    private static Access nearest(int index, Edge e, double x, double y) {
        Access best = null;
        for (int i = 1; i < e.x.length; i++) {
            double dx = e.x[i] - e.x[i - 1], dy = e.y[i] - e.y[i - 1], size = dx * dx + dy * dy;
            double t = size == 0 ? 0 : Math.clamp(((x - e.x[i - 1]) * dx + (y - e.y[i - 1]) * dy) / size, 0, 1);
            double px = e.x[i - 1] + t * dx, py = e.y[i - 1] + t * dy, off = Math.hypot(x - px, y - py);
            if (best == null || off < best.off()) best = new Access(index, e.along[i - 1] + t * (e.along[i] - e.along[i - 1]), off, px, py);
        }
        return best;
    }

    private static int cell(double v) {
        return (int) Math.floor(v / CELL);
    }

    private static long key(int cx, int cy) {
        return ((long) cx << 32) | (cy & 0xffffffffL);
    }
}
