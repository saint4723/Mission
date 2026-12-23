package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.saint4723.mobilityops.assign.Allocator;
import io.github.saint4723.mobilityops.assign.MatchingAllocator;
import io.github.saint4723.mobilityops.assign.NearestAllocator;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;

/** 여러 요청과 차량을 함께 놓고 정하는 할당. 엔진이 답을 확인하는지와, 떠난 차량을 바꾸는 규칙을 확인한다. */
class AllocationTest extends PlatformTest {
    static final String ROBOT = "robot-naseong", CALL = "drt-sejong-north";
    @Autowired Allocator original;
    @Autowired Travel travel;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    @AfterEach
    void restore() {
        use(original);
    }

    void use(Allocator a) {
        ReflectionTestUtils.setField(engine, "allocator", a);
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    Mission deliver(Point from, Point to) {
        return find(platform.order(new DeliveryPlanner.Request(ROBOT, null, from, to, 1.0, "S", "ambient", "pin", 120, false)));
    }

    Mission call(Point from, Point to) {
        return find(platform.call(new CallPlanner.Request(CALL, from, to, 1, null)));
    }

    String agent(Mission m) {
        return m.tasks.getFirst().agentId;
    }

    String log() {
        return events.after(0).stream().map(e -> e.at() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    /** 두 번째 차량과 로봇의 거점을 멀리 옮긴다 */
    void secondBase() throws Exception {
        Path f = repo.resolve("YAML/fleet/sejong-fleet.yaml");
        String s = Files.readString(f).replace("\r\n", "\n"); // Windows에서 받으면 줄바꿈이 다르다
        s = s.replace("agents:\n", """
                  - id: depot-far
                    name: 먼 차고지
                    kind: depot
                    location: { mapId: demo-map, x: 2000, y: 1400 }
                  - id: base-far
                    name: 먼 로봇 거점
                    kind: robotBase
                    location: { mapId: demo-map, x: 800, y: 600 }
                agents:
                """.replaceAll("(?m)^  (?= *-|    )", "  "));
        for (String[] x : new String[][] {{"PBV-02", "depot-city-hall", "depot-far"}, {"DR-02", "base-naseong", "base-far"}}) {
            int at = s.indexOf("home: " + x[1], s.indexOf("- id: " + x[0]));
            s = s.substring(0, at) + "home: " + x[2] + s.substring(at + 6 + x[1].length());
        }
        Files.writeString(f, s);
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    double toPickup(Mission... ms) {
        platform.advance(1);
        double sum = 0;
        for (Mission m : ms) sum += Math.hypot(fleet.agent(agent(m)).homeX() - m.delivery.pickupX, fleet.agent(agent(m)).homeY() - m.delivery.pickupY);
        return sum;
    }

    @Test
    void requestsInHandAreMatchedTogether() throws Exception {
        secondBase();
        Point middle = new Point(430, 320), west = new Point(90, 100), door = new Point(500, 300);
        Mission a = deliver(middle, door), b = deliver(west, door);
        double together = toPickup(a, b);
        assertEquals("DR-02", agent(a)); // 가운데는 DR-01이 조금 더 가깝지만 서쪽 배송은 DR-01이 훨씬 가깝다
        assertEquals("DR-01", agent(b));
        platform.reset(TUESDAY.withHour(13));
        use(new NearestAllocator());
        a = deliver(middle, door);
        b = deliver(west, door);
        assertTrue(toPickup(a, b) > together + 500);
        assertEquals("DR-01", agent(a));
    }

    @Test
    void aLaterRequestCanTakeTheRobotThatAlreadyLeft() throws Exception {
        secondBase();
        Mission a = deliver(new Point(430, 320), new Point(500, 300));
        platform.advance(5);
        assertEquals("DR-01", agent(a));
        Mission b = deliver(new Point(90, 100), new Point(500, 300));
        platform.advance(1);
        assertEquals("DR-02", agent(a));
        assertEquals("DR-01", agent(b));
        assertTrue(happened("switched"), log());
        while (!a.state.isFinal() || !b.state.isFinal()) platform.advance(10);
        assertEquals(Result.DELIVERED, a.delivery.result, log());
        assertEquals(Result.DELIVERED, b.delivery.result, log());
    }

    @Test
    void aRobotAtThePickupIsNotSwapped() throws Exception {
        secondBase();
        Mission a = deliver(new Point(430, 320), new Point(500, 300));
        while (a.tasks.getFirst().progress == 0) platform.advance(5);
        Mission b = deliver(new Point(420, 310), new Point(500, 300));
        platform.advance(30);
        assertEquals("DR-01", agent(a));
        assertEquals("DR-02", agent(b));
        assertFalse(happened("switched"));
    }

    @Test
    void aRepairedCarNearThePassengerTakesOver() throws Exception {
        secondBase();
        platform.fault("PBV-02", true);
        Mission c = call(new Point(1900, 1300), new Point(500, 500));
        Instant promise = c.call.deadline;
        platform.advance(30);
        assertEquals("PBV-01", agent(c));
        platform.fault("PBV-02", false);
        platform.advance(2);
        assertEquals("PBV-02", agent(c), log());
        assertTrue(events.after(0).stream().anyMatch(e -> e.message().startsWith("승객 알림: 차량이 PBV-02로 바뀜")), log());
        assertEquals(VehicleState.Mode.MOVING, fleet.state("PBV-01").mode()); // 거점으로 돌아간다
        assertFalse(engine.busy("PBV-01"));
        while (!c.state.isFinal()) platform.advance(10);
        assertEquals(Result.DELIVERED, c.call.result, log());
        assertTrue(c.call.boardedAt.isBefore(promise), log());
    }

    /** 먼저 탄 승객과의 약속을 깨면서까지 합을 줄이지 않는다 */
    @Test
    void aPromisedPickupTimeIsKept() throws Exception {
        secondBase();
        Random r = new Random(3);
        List<Mission> calls = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            try {
                calls.add(call(new Point(r.nextInt(-500, 2500), r.nextInt(200, 1800)), new Point(r.nextInt(-500, 2500), r.nextInt(200, 1800))));
            } catch (IllegalArgumentException noCar) {
                // 최대 대기 안에 갈 차량이 없음
            }
            if (i % 7 == 3) platform.fault("PBV-0" + (1 + r.nextInt(2)), true);
            platform.advance(r.nextInt(60, 400));
            platform.fault("PBV-01", false);
            platform.fault("PBV-02", false);
        }
        platform.advance(3600);
        assertTrue(calls.size() > 25);
        for (Mission m : calls) {
            assertTrue(m.state.isFinal(), log());
            boolean broke = events.after(0).stream().anyMatch(e -> "agentFailure".equals(e.type()));
            assertTrue(broke);
        }
    }

    // ---------- 바꿔 끼운 알고리즘 ----------

    void deliversWith(Allocator a, String complaint) {
        use(a);
        Mission m = deliver(new Point(300, 200), new Point(500, 300));
        platform.advance(3);
        assertNotNull(agent(m), log());
        List<String> alerts = events.after(0).stream().filter(e -> e.type().equals("allocatorFailed")).map(e -> e.message()).toList();
        assertEquals(1, alerts.size(), log());
        assertTrue(alerts.getFirst().contains(complaint), alerts.toString());
    }

    @Test
    void aBrokenAllocatorIsReplacedAndReported() {
        deliversWith((now, jobs) -> { throw new IllegalStateException("모델 없음"); }, "모델 없음");
    }

    @Test
    void anAnswerOutsideTheCandidatesIsRefused() {
        deliversWith((now, jobs) -> Map.of(jobs.getFirst().missionId(), "PBV-01"), "후보가 아닌 PBV-01");
    }

    @Test
    void anAnswerUsingOneVehicleTwiceIsRefused() {
        use((now, jobs) -> jobs.stream().collect(Collectors.toMap(Allocator.Job::missionId, j -> "DR-01")));
        Mission a = deliver(new Point(300, 200), new Point(500, 300)), b = deliver(new Point(310, 200), new Point(500, 300));
        platform.advance(1);
        assertNotEquals(agent(a), agent(b));
        assertTrue(happened("allocatorFailed"));
    }

    // ---------- 과제 목표: 120대, 1초 ----------

    /** 로봇 거점 여섯 곳에 스무 대씩. 실제 세종 길망으로 잰다 */
    void bigFleet() throws Exception {
        StringBuilder s = new StringBuilder("""
                apiVersion: mission.platform/v1alpha1
                kind: Fleet
                metadata: { id: big-fleet, title: 큰 시험 }
                sites:
                """);
        int[][] bases = {{-100, -100}, {800, -100}, {-100, 600}, {800, 600}, {350, 250}, {400, 650}};
        for (int i = 0; i < bases.length; i++) s.append("  - { id: big-" + i + ", name: 거점 " + i + ", kind: robotBase, location: { mapId: demo-map, x: " + bases[i][0] + ", y: " + bases[i][1] + " } }\n");
        s.append("agents:\n");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            String id = "BIG-%03d".formatted(i);
            ids.add(id);
            s.append("""
                      - id: %s
                        type: robot
                        name: 로봇 %d
                        capabilities: [navigate.sidewalk, cargo.carry, cargo.lock, cargo.unload]
                        cargo: { maxWeightKg: 20, sizes: [S, M] }
                        home: big-%d
                        odd: { zones: [sidewalk-zone], timeOfDay: [day], weather: [clear], maxSpeedKph: 6, minSidewalkWidthM: 1.2, maxSlopePct: 10 }
                    """.formatted(id, i, i % 6));
        }
        Files.writeString(repo.resolve("YAML/fleet/big-fleet.yaml"), s);
        Path f = repo.resolve("YAML/assignments/weekday-2027-03.yaml");
        Files.writeString(f, Files.readString(f).replace("[DR-01, DR-02]", ids.toString()));
        Files.createDirectories(repo.resolve("road-network"));
        Files.copy(Path.of(System.getProperty("mission.repo"), "road-network", "sejong.json"), repo.resolve("road-network/sejong.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        platform.reset(TUESDAY.withHour(11));
        assertEquals(List.of(), platform.configErrors());
    }

    static final int REQUESTS = Integer.getInteger("bench.requests", 120);

    @AfterEach
    void small() throws Exception {
        Files.deleteIfExists(repo.resolve("YAML/fleet/big-fleet.yaml"));
        Files.deleteIfExists(repo.resolve("road-network/sejong.json"));
    }

    @Test
    void assigns120RobotsAtOnceWithinASecond() throws Exception {
        bigFleet();
        Random r = new Random(5);
        List<Mission> all = new ArrayList<>();
        for (int i = 0; i < 120; i++) all.add(deliver(new Point(r.nextInt(-190, 890), r.nextInt(-190, 690)), new Point(r.nextInt(-190, 890), r.nextInt(-190, 690))));
        long from = System.nanoTime();
        platform.advance(1);
        Duration took = Duration.ofNanos(System.nanoTime() - from);
        System.out.println("BENCH 120건 한꺼번에: 할당 " + engine.allocationMs() + "ms, 저장까지 " + took.toMillis() + "ms");
        assertEquals(120, all.stream().map(this::agent).distinct().count());
        assertTrue(engine.allocationMs() < 1000, engine.allocationMs() + "ms");
    }

    /** 점심때처럼 한꺼번에 몰린 요청. 로봇이 픽업지까지 가는 시간의 합을 견준다 */
    @Test
    void aBurstIsServedSoonerThanNearestFirst() throws Exception {
        bigFleet();
        double[] sum = new double[2];
        for (int k = 0; k < 2; k++) {
            use(k == 0 ? new NearestAllocator() : new MatchingAllocator());
            Random r = new Random(17);
            for (int n = 0; n < 5; n++) {
                platform.reset(TUESDAY.withHour(11));
                List<Mission> all = new ArrayList<>();
                for (int i = 0; i < 100; i++) all.add(deliver(new Point(r.nextInt(-190, 890), r.nextInt(-190, 690)), new Point(r.nextInt(-190, 890), r.nextInt(-190, 690))));
                platform.advance(1);
                for (Mission m : all) sum[k] += travel.seconds(fleet.agent(agent(m)), fleet.agent(agent(m)).homeX(), fleet.agent(agent(m)).homeY(), m.delivery.pickupX, m.delivery.pickupY) / 500;
            }
        }
        System.out.println("BENCH 100건 몰림, 픽업까지 평균: 가까운 순 " + Math.round(sum[0]) + "초, 함께 맞춤 " + Math.round(sum[1]) + "초");
        assertTrue(sum[1] < sum[0] * 0.98, sum[1] + " / " + sum[0]);
    }

    /** 하나씩 들어오고 로봇이 넉넉하면 두 방법이 비슷하다. 바꾸는 규칙 때문에 나빠지지는 않아야 한다 */
    @Test
    void aSteadyFlowIsServedNoLater() throws Exception {
        bigFleet();
        double[] mean = new double[2];
        for (int k = 0; k < 2; k++) {
            use(k == 0 ? new NearestAllocator() : new MatchingAllocator());
            platform.reset(TUESDAY.withHour(11));
            Random r = new Random(11);
            List<Mission> all = new ArrayList<>();
            List<Double> waits = new ArrayList<>();
            long from = System.nanoTime();
            for (int i = 0; i < REQUESTS; i++) {
                all.add(deliver(new Point(r.nextInt(-190, 890), r.nextInt(-190, 690)), new Point(r.nextInt(-190, 890), r.nextInt(-190, 690))));
                platform.advance(r.nextInt(1, 60));
            }
            platform.advance(5400);
            for (Mission m : all) {
                assertEquals(Result.DELIVERED, m.delivery.result, m.title);
                waits.add((double) Duration.between(m.startAt, m.delivery.finishedAt).toSeconds());
            }
            mean[k] = waits.stream().mapToDouble(d -> d).average().orElseThrow();
            System.out.println("BENCH " + (k == 0 ? "가까운 순" : "함께 맞춤") + " 평균 " + Math.round(mean[k]) + "초, 가장 오래 " + waits.stream().mapToDouble(d -> d).max().orElseThrow() + "초, 바꿈 " + events.after(0).stream().filter(e -> e.type().equals("switched")).count() + "번, 계산 " + (System.nanoTime() - from) / 1_000_000 + "ms");
        }
        assertTrue(mean[1] < mean[0] * 1.01, mean[1] + " / " + mean[0]);
    }
}
