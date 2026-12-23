package io.github.saint4723.mobilityops.assign;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 기다리는 일과 차량을 한꺼번에 놓고, 도착까지 걸리는 시간의 합이 가장 짧은 짝을 찾는다 (헝가리안 방법).
 * 차량이 모자라면 먼저 들어온 일부터 받는다. 멀리 있는 일이 뒤로 밀리기만 하는 일이 없다.
 */
@Component
@ConditionalOnProperty(name = "mobility.allocator", havingValue = "matching", matchIfMissing = true)
public class MatchingAllocator implements Allocator {
    /** 이미 가고 있는 차량을 바꾸려면 한 대마다 적어도 이만큼은 빨라져야 한다 */
    static final double SWITCH_SEC = 120;
    /** 늦는 1초는 이동 시간 몇 초만큼 나쁜지 */
    static final double LATE = 10;
    /** 시간이 같으면 배터리가 많은 차량을 고른다 (1%마다 초) */
    private static final double BATTERY = 0.001;

    @Override
    public Map<String, String> assign(Instant now, List<Job> jobs) {
        // 줄은 일, 칸은 차량이다. 앞 줄부터 넣으므로 이미 가고 있는 일이 차량을 잃지 않는다
        List<Job> rows = new ArrayList<>(jobs);
        rows.sort(Comparator.comparing(j -> j.current() == null)); // 순서를 지키는 정렬이다
        Map<String, Integer> columns = new TreeMap<>(); // 시간이 같으면 늘 같은 답이 나오게 id 순으로 둔다
        for (Job j : rows) for (Option o : j.options()) columns.put(o.agent().id(), 0);
        List<String> ids = List.copyOf(columns.keySet());
        for (int i = 0; i < ids.size(); i++) columns.put(ids.get(i), i);
        double[][] cost = new double[rows.size()][ids.size()];
        for (int i = 0; i < cost.length; i++) {
            Job j = rows.get(i);
            Arrays.fill(cost[i], Double.POSITIVE_INFINITY);
            double spare = j.due() == null ? Double.POSITIVE_INFINITY : Duration.between(now, j.due()).toSeconds();
            for (Option o : j.options()) {
                double c = o.seconds() + LATE * Math.max(0, o.seconds() - Math.max(0, spare)) - BATTERY * o.state().batteryPct();
                cost[i][columns.get(o.agent().id())] = o.agent().id().equals(j.current()) ? c - SWITCH_SEC : c;
            }
        }
        int[] match = match(cost, ids.size());
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < match.length; i++) if (match[i] >= 0) out.put(rows.get(i).missionId(), ids.get(match[i]));
        return out;
    }

    /**
     * 줄마다 서로 다른 칸을 골라 값의 합을 가장 작게 한다. 무한대는 고를 수 없는 칸이다.
     * 줄을 차례로 넣으며, 앞 줄이 칸을 잃지 않고는 넣을 수 없는 줄은 -1로 남긴다.
     */
    static int[] match(double[][] cost, int columns) {
        int rows = cost.length;
        double[] u = new double[rows], v = new double[columns];
        int[] rowOf = new int[columns], out = new int[rows];
        Arrays.fill(rowOf, -1);
        Arrays.fill(out, -1);
        for (int row = 0; row < rows; row++) {
            double[] least = new double[columns];
            int[] from = new int[columns]; // 이 칸에 오기 전의 칸. 처음이면 -1
            boolean[] seen = new boolean[columns];
            Arrays.fill(least, Double.POSITIVE_INFINITY);
            int at = -1, r = row;
            while (r >= 0) {
                if (at >= 0) seen[at] = true;
                double step = Double.POSITIVE_INFINITY;
                int next = -1;
                for (int c = 0; c < columns; c++) {
                    if (seen[c]) continue;
                    double left = cost[r][c] - u[r] - v[c];
                    if (left < least[c]) {
                        least[c] = left;
                        from[c] = at;
                    }
                    if (least[c] < step) {
                        step = least[c];
                        next = c;
                    }
                }
                if (next < 0) break; // 더 갈 곳이 없다
                u[row] += step;
                for (int c = 0; c < columns; c++) {
                    if (seen[c]) {
                        u[rowOf[c]] += step;
                        v[c] -= step;
                    } else {
                        least[c] -= step;
                    }
                }
                at = next;
                r = rowOf[at];
            }
            if (r >= 0) continue;
            while (at >= 0) { // 온 길을 되짚으며 한 칸씩 물려준다
                int before = from[at];
                rowOf[at] = before < 0 ? row : rowOf[before];
                out[rowOf[at]] = at;
                at = before;
            }
        }
        return out;
    }
}
