package io.github.saint4723.mobilityops.road;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mobilityops.PlatformTest;
import io.github.saint4723.mobilityops.road.RoadNetwork.Mode;
import io.github.saint4723.mobilityops.road.RoadNetwork.Route;

/** 길 찾기. 작은 길망으로 규칙을, 저장소의 세종 길망으로 규모와 앞뒤가 맞는지를 확인한다. */
class RoadNetworkTest {
    static final GeoFrame FRAME = new GeoFrame("demo-map", 36.4801, 127.289);
    static RoadNetwork sejong;
    @TempDir Path dir;

    @BeforeAll
    static void load() throws Exception {
        sejong = RoadNetwork.load(PlatformTest.sejongRoads(), FRAME);
    }

    /** 선마다 {시작 점, 끝 점, 정방향, 역방향, 보행, x1, y1, x2, y2, ...} */
    RoadNetwork small(double[]... edges) throws Exception {
        StringBuilder s = new StringBuilder("{\"edges\":[");
        for (double[] e : edges) {
            if (s.charAt(s.length() - 1) == ']') s.append(',');
            s.append(String.format("[%d,%d,%d,%d,%d,[", (int) e[0], (int) e[1], (int) e[2], (int) e[3], (int) e[4]));
            long lat = 0, lon = 0;
            for (int i = 5; i < e.length; i += 2) {
                GeoFrame.LatLon p = FRAME.toLatLon(e[i], e[i + 1]);
                long a = Math.round(p.lat() * 1e6), b = Math.round(p.lon() * 1e6);
                s.append(i > 5 ? "," : "").append(a - lat).append(',').append(b - lon);
                lat = a;
                lon = b;
            }
            s.append("]]");
        }
        Path f = dir.resolve("small.json");
        Files.writeString(f, s + "]}");
        return RoadNetwork.load(f, FRAME);
    }

    /** 가로 1km, 세로 1km인 네모 길. 아래 변은 동쪽으로만 가는 일방통행이고 왼쪽 변은 배송로봇만 다닌다 */
    RoadNetwork square() throws Exception {
        return small(new double[] {0, 1, 50, 0, 1, 0, 0, 1000, 0}, new double[] {1, 2, 50, 50, 1, 1000, 0, 1000, 1000},
                new double[] {2, 3, 50, 50, 1, 1000, 1000, 0, 1000}, new double[] {3, 0, 0, 0, 1, 0, 1000, 0, 0}, new double[] {3, 0, 30, 30, 0, 0, 1000, -500, 500, 0, 0});
    }

    @Test
    void followsTheRoadInsteadOfAStraightLine() throws Exception {
        assertEquals(1500, square().route(Mode.CAR, 50, 500, 0, 1000, 1000).metres(), 2);
        assertEquals(1500 / 50.0 * 3.6, square().route(Mode.CAR, 50, 500, 0, 1000, 1000).seconds(), 0.2);
    }

    @Test
    void carsObeyOneWayAndRobotsDoNot() throws Exception {
        RoadNetwork r = square();
        assertEquals(400, r.route(Mode.CAR, 50, 300, 0, 700, 0).metres(), 1);
        assertTrue(r.route(Mode.CAR, 50, 700, 0, 300, 0).metres() > 3900, "일방통행을 거슬러 가지 않고 한 바퀴 돈다");
        assertEquals(400, r.route(Mode.WALK, 6, 700, 0, 300, 0).metres(), 1);
    }

    @Test
    void eachUsesItsOwnRoads() throws Exception {
        RoadNetwork r = square();
        assertEquals(1000, r.route(Mode.WALK, 6, 0, 1000, 0, 0).metres(), 2);
        Route car = r.route(Mode.CAR, 50, 0, 1000, 0, 0);
        assertEquals(2 * Math.hypot(500, 500), car.metres(), 2);
        assertEquals(car.metres() / 30 * 3.6, car.seconds(), 0.2); // 도로의 제한 속도가 차량보다 낮으면 그것을 따른다
    }

    @Test
    void goesStraightWhereThereIsNoRoad() throws Exception {
        RoadNetwork r = square();
        assertNull(r.route(Mode.CAR, 50, 500, -400, 1000, 1000));
        assertNull(r.route(Mode.CAR, 50, 1000, 1000, 500, 400));
        assertEquals(1550, r.route(Mode.CAR, 50, 500, -50, 1000, 1000).metres(), 2); // 길 옆이면 길까지 나와서 간다
        assertEquals(Double.POSITIVE_INFINITY, r.offRoad(Mode.CAR, 500, 500));
    }

    /** 차로가 나뉜 길에서는 가는 방향의 차로에 붙는다. 정류장이 어느 쪽에 찍혔든 한참 돌아가지 않는다 */
    @Test
    void usesTheNearSideOfADividedRoad() throws Exception {
        RoadNetwork r = small(new double[] {0, 1, 50, 0, 0, 0, 0, 2000, 0}, new double[] {2, 3, 50, 0, 0, 2000, 15, 0, 15}, new double[] {1, 2, 50, 50, 0, 2000, 0, 2000, 15}, new double[] {3, 0, 50, 50, 0, 0, 15, 0, 0});
        assertTrue(r.route(Mode.CAR, 50, 500, -3, 1500, -3).metres() < 1040);
        assertTrue(r.route(Mode.CAR, 50, 1500, -3, 500, -3).metres() < 1040);
    }

    @Test
    void sejongRoutesAreConsistent() {
        Random rnd = new Random(1);
        int found = 0;
        for (int i = 0; i < 400; i++) {
            Mode m = i % 2 == 0 ? Mode.CAR : Mode.WALK;
            double cap = m == Mode.CAR ? 50 : 6;
            double x = rnd.nextDouble(-2500, 3500), y = rnd.nextDouble(-500, 3000), tx = rnd.nextDouble(-2500, 3500), ty = rnd.nextDouble(-500, 3000);
            Route r = sejong.route(m, cap, x, y, tx, ty);
            if (r == null) continue;
            found++;
            int n = r.kph().length;
            assertEquals(x, r.x()[0]);
            assertEquals(tx, r.x()[n], 1e-6);
            assertEquals(ty, r.y()[n], 1e-6);
            assertTrue(r.metres() >= Math.hypot(tx - x, ty - y) - 1e-6);
            for (double v : r.kph()) assertTrue(v > 0 && v <= cap);
            // 가는 길의 한 점에서 다시 물으면 남은 만큼만 걸린다
            int k = n / 2;
            double left = 0;
            for (int j = k; j < n; j++) left += r.length(j) / r.kph()[j] * 3.6;
            Route rest = sejong.route(m, cap, r.x()[k], r.y()[k], tx, ty);
            assertNotNull(rest);
            assertTrue(rest.seconds() <= left + 0.1 && rest.seconds() >= left - 15, m + " " + i + ": 남은 " + left + "초인데 " + rest.seconds());
        }
        assertTrue(found > 250, found + "개만 찾음");
    }

    @Test
    void askingEverySecondIsCheap() {
        sejong.route(Mode.CAR, 50, 0, 0, 2000, 1500);
        long from = System.nanoTime();
        for (int i = 0; i < 20_000; i++) sejong.route(Mode.CAR, 50, i % 1000, i % 700, 2000, 1500);
        double ms = (System.nanoTime() - from) / 1e6 / 20_000;
        assertTrue(ms < 1, "한 번에 " + ms + "ms");
    }
}
