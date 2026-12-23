package io.github.saint4723.mobilityops.assign;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.assign.Allocator.Job;
import io.github.saint4723.mobilityops.assign.Allocator.Option;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.VehicleState;

class AllocatorTest {
    static final Instant NOW = Instant.parse("2027-03-02T02:00:00Z");
    final Allocator matching = new MatchingAllocator(), nearest = new NearestAllocator();

    static Option to(String id, double seconds) {
        return to(id, seconds, 80);
    }

    static Option to(String id, double seconds, double battery) {
        Agent a = new Agent(id, "robot", id, Set.of(), 0, "base", 0, 0, null, null);
        return new Option(a, new VehicleState(id, 0, 0, 0, battery, VehicleState.Mode.IDLE, false, null, 0, null, NOW, null), seconds);
    }

    static Job job(String id, String current, Instant due, Option... options) {
        return new Job(id, id + "-1", 0, 0, due, current, List.of(options));
    }

    @Test
    void pairsForTheLeastTotalTime() {
        List<Job> jobs = List.of(job("a", null, null, to("R1", 100), to("R2", 120)), job("b", null, null, to("R1", 110), to("R2", 900)));
        assertEquals(Map.of("a", "R2", "b", "R1"), matching.assign(NOW, jobs));
        assertEquals(Map.of("a", "R1", "b", "R2"), nearest.assign(NOW, jobs));
    }

    @Test
    void servesTheEarlierRequestWhenVehiclesAreShort() {
        List<Job> jobs = List.of(job("first", null, null, to("R1", 3000)), job("second", null, null, to("R1", 10)));
        assertEquals(Map.of("first", "R1"), matching.assign(NOW, jobs));
        // 앞 일을 다른 차량으로 돌려 둘 다 보낼 수 있으면 그렇게 한다
        jobs = List.of(job("first", null, null, to("R1", 10), to("R2", 500)), job("second", null, null, to("R1", 10)));
        assertEquals(Map.of("first", "R2", "second", "R1"), matching.assign(NOW, jobs));
    }

    @Test
    void changesAMovingVehicleOnlyWhenItPays() {
        assertEquals(Map.of("a", "R1"), matching.assign(NOW, List.of(job("a", "R1", null, to("R1", 400), to("R2", 300)))));
        assertEquals(Map.of("a", "R2"), matching.assign(NOW, List.of(job("a", "R1", null, to("R1", 400), to("R2", 200)))));
        // 가고 있는 일은 먼저 들어온 일에도 차량을 잃지 않는다
        assertEquals(Map.of("moving", "R1"), matching.assign(NOW, List.of(job("older", null, null, to("R1", 10)), job("moving", "R1", null, to("R1", 900)))));
    }

    @Test
    void avoidsBeingLate() {
        List<Job> jobs = List.of(job("a", null, NOW.plusSeconds(3600), to("R1", 100), to("R2", 400)), job("b", null, NOW.plusSeconds(200), to("R1", 150), to("R2", 300)));
        assertEquals(Map.of("a", "R2", "b", "R1"), matching.assign(NOW, jobs));
        // 이미 늦었으면 조금이라도 빠른 차량이 간다
        assertEquals(Map.of("a", "R1"), matching.assign(NOW, List.of(job("a", null, NOW.minusSeconds(60), to("R1", 100), to("R2", 101)))));
    }

    @Test
    void prefersTheFullerBatteryWhenTimesAreEqual() {
        assertEquals(Map.of("a", "R2"), matching.assign(NOW, List.of(job("a", null, null, to("R1", 100, 40), to("R2", 100, 90)))));
        assertEquals(Map.of("a", "R1"), matching.assign(NOW, List.of(job("a", null, null, to("R2", 100), to("R1", 100)))));
        assertEquals(Map.of(), matching.assign(NOW, List.of(job("a", null, null))));
        assertEquals(Map.of(), matching.assign(NOW, List.of()));
    }

    /** 작은 문제에서 모든 짝을 다 따져 본 답과 같은지. 먼저 온 일을 받는 것이 우선이고 그다음이 합이다 */
    @Test
    void matchesBruteForce() {
        Random r = new Random(7);
        for (int n = 0; n < 3000; n++) {
            int rows = 1 + r.nextInt(5), cols = 1 + r.nextInt(5);
            double[][] cost = new double[rows][cols];
            for (double[] c : cost) for (int j = 0; j < cols; j++) c[j] = r.nextInt(3) == 0 ? Double.POSITIVE_INFINITY : r.nextInt(100) - 20;
            int[] got = MatchingAllocator.match(cost, cols);
            List<double[]> best = new ArrayList<>(List.of(new double[] {-1, 0}));
            brute(cost, 0, 0, 0, 0, best);
            double sum = 0;
            int served = 0, used = 0;
            for (int i = 0; i < rows; i++) {
                if (got[i] < 0) continue;
                assertEquals(0, used >> got[i] & 1);
                used |= 1 << got[i];
                served |= 1 << rows - 1 - i;
                sum += cost[i][got[i]];
            }
            assertEquals(best.getFirst()[0], served, Arrays.deepToString(cost));
            assertEquals(best.getFirst()[1], sum, 1e-9, Arrays.deepToString(cost));
        }
    }

    private static void brute(double[][] cost, int row, int used, int served, double sum, List<double[]> best) {
        if (row == cost.length) {
            double[] b = best.getFirst();
            if (served > b[0] || served == b[0] && sum < b[1]) best.set(0, new double[] {served, sum});
            return;
        }
        brute(cost, row + 1, used, served, sum, best);
        for (int c = 0; c < cost[row].length; c++) {
            if ((used >> c & 1) == 0 && cost[row][c] < Double.POSITIVE_INFINITY) brute(cost, row + 1, used | 1 << c, served | 1 << cost.length - 1 - row, sum + cost[row][c], best);
        }
    }
}
