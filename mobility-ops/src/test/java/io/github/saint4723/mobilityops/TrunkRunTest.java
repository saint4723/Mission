package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.saint4723.mobilityops.link.SimulatorLink.Person;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.RelayPlanner.Request;

/** 연계 배송의 간선을 고정노선 운행편으로 나른다. PBV는 시각표대로만 다니고, 맞추지 못한 화물과 로봇은 다음 편으로 간다. */
class TrunkRunTest extends PlatformTest {
    static final String LINE = "trunk-line";
    static final List<String> ADDED = List.of("YAML/routes/trunk-route.yaml", "YAML/services/trunk-line.yaml", "YAML/fleet/trunk-fleet.yaml", "YAML/assignments/trunk-line.yaml");

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        write(ADDED.get(0), """
                apiVersion: mission.platform/v1alpha1
                kind: Route
                metadata: { id: trunk-route, version: "0.1.0", title: 간선 노선 }
                odd: road-zone
                shape: round-trip
                stops:
                  - { id: T-WEST, name: 서쪽 정류장, location: { mapId: demo-map, x: 500, y: 300 }, dwellSec: 120 }
                  - { id: T-MID, name: 가운데 정류장, location: { mapId: demo-map, x: 1300, y: 800 } }
                  - { id: T-EAST, name: 동쪽 정류장, location: { mapId: demo-map, x: 2200, y: 1400 }, dwellSec: 120 }
                """);
        write(ADDED.get(1), """
                apiVersion: mission.platform/v1alpha1
                kind: ServiceConfig
                metadata: { id: trunk-line, title: 간선 노선 서비스 }
                serviceType: pbv-route
                hours:
                  - { days: [mon, tue, wed, thu, fri], from: "09:00", to: "18:00" }
                odd: { zones: [road-zone], timeOfDay: [day], weather: [clear] }
                pbvRoute: { route: trunk-route, headwayMin: 20, robotBoarding: true }
                """);
        write(ADDED.get(2), """
                apiVersion: mission.platform/v1alpha1
                kind: Fleet
                metadata: { id: trunk-fleet, title: 간선 차량 }
                sites:
                  - { id: depot-trunk, name: 간선 차고지, kind: depot, location: { mapId: demo-map, x: 600, y: 350 } }
                agents:
                """ + pbv("PBV-21") + pbv("PBV-22"));
        write(ADDED.get(3), """
                apiVersion: mission.platform/v1alpha1
                kind: Assignment
                metadata: { id: trunk-line, title: 간선 할당 }
                validFrom: "2027-03-01"
                validTo: "2027-03-31"
                entries:
                  - { service: { kind: pbvRoute, ref: trunk-line }, agents: [PBV-21, PBV-22] }
                """);
        edit("relay-hubs/relay-demo.yaml", "    location: { mapId: demo-map, x: 500, y: 300 }\n", "    location: { mapId: demo-map, x: 500, y: 300 }\n    stop: T-WEST\n");
        edit("relay-hubs/relay-demo.yaml", "    location: { mapId: demo-map, x: 2200, y: 1400 }\n", "    location: { mapId: demo-map, x: 2200, y: 1400 }\n    stop: T-EAST\n");
        edit("YAML/services/relay-sejong-demo.yaml", "  maxWeightKg: 20\n", "  maxWeightKg: 20\n  trunkRoutes: [trunk-line]\n");
        edit("YAML/assignments/relay-demo-2027-03.yaml", "PBV-11, PBV-12, ", "");
        platform.reset(TUESDAY.withHour(8).withMinute(30));
        assertEquals(List.of(), platform.configErrors());
        until("11:00");
    }

    static String pbv(String id) {
        return """
                  - id: %s
                    type: pbv
                    name: %s
                    capabilities: [navigate.road, passenger.board, passenger.carry, cargo.carry, cargo.lock, cargo.unload, robot.carry]
                    passengerCapacity: 8
                    cargo: { maxWeightKg: 10, sizes: [S, M], temperatures: [ambient, chilled] }
                    home: depot-trunk
                    odd: { zones: [road-zone], timeOfDay: [day, night], weather: [clear, rain], maxSpeedKph: 50 }
                """.formatted(id, id).indent(2);
    }

    static void write(String file, String text) throws Exception {
        Files.writeString(repo.resolve(file), text);
    }

    static void edit(String file, String from, String to) throws Exception {
        Path f = repo.resolve(file);
        String s = Files.readString(f).replace("\r\n", "\n");
        assertTrue(s.contains(from), file + ": " + from);
        Files.writeString(f, s.replace(from, to));
    }

    @AfterEach
    void clean() throws Exception {
        for (String f : ADDED) Files.deleteIfExists(repo.resolve(f));
        copyRepo();
    }

    Mission order(String method, double kg) {
        return find(platform.relay(new Request("relay-sejong-demo", new Point(420, 260), new Point(2300, 1500), kg, "S", null, "pin", 120, method, false)));
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    void advanceUntil(BooleanSupplier done, String what) {
        for (int i = 0; i < 4 * 3600 && !done.getAsBoolean(); i++) platform.advance(1);
        assertTrue(done.getAsBoolean(), what + "\n" + log());
    }

    String log() {
        return events.after(0).stream().filter(e -> !e.type().startsWith("trip")).map(e -> e.at() + " " + e.type() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    /** 운행편은 화물 때문에 늦어지지 않는다 */
    void runsOnTime() {
        for (Mission m : engine.missions()) if (m.serviceId.equals(LINE)) for (var t : m.trips) {
            if (t.state != TripState.RUNNING && t.state != TripState.COMPLETED) continue;
            assertTrue(Duration.between(t.departure, t.actualDeparture).toSeconds() < 10, t.key + " " + t.actualDeparture);
        }
    }

    void delivered(Mission m) {
        advanceUntil(() -> m.state.isFinal(), "끝나지 않음");
        assertEquals(State.COMPLETED, m.state, log());
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        assertNull(m.relay.ride.agentId);
        runsOnTime();
    }

    @ParameterizedTest
    @ValueSource(strings = {"staffManual", "lockerVia", "robotBoarding"})
    void goesByTheTimetable(String method) {
        Mission m = order(method, 3);
        assertNotNull(m.relay.ride.key);
        assertNotNull(m.relay.ride.departs);
        platform.advance(5);
        var eta = engine.eta(m);
        String key = m.relay.ride.key;
        var departs = m.relay.ride.departs;
        advanceUntil(() -> m.relay.ride.agentId != null, "싣지 못함");
        assertTrue(platform.now().isBefore(departs), "시각표 출발 전에 실음");
        String pbv = m.relay.ride.agentId;
        assertTrue(pbv.startsWith("PBV-2"));
        advanceUntil(() -> platform.now().isAfter(departs.plusSeconds(60)), "출발");
        assertTrue(fleet.state(pbv).x() > 510, "간선을 이동 중");
        if (method.equals("robotBoarding")) assertEquals(fleet.state(pbv).x(), fleet.state(m.tasks.getFirst().agentId).x(), 0.01);
        else assertEquals(pbv + "의 1번 구획", m.relay.heldAt);
        delivered(m);
        assertEquals(key, m.relay.ride.key, "처음 잡은 편을 탐");
        assertTrue(Math.abs(Duration.between(eta, m.delivery.finishedAt).toSeconds()) < 240, "예상 " + eta + ", 실제 " + m.delivery.finishedAt + "\n" + log());
        assertEquals(!method.equals("robotBoarding"), happened("freightArrived"));
        assertTrue(events.openAlerts().isEmpty(), log());
        assertEquals(method.equals("lockerVia"), happened("staffTask"));
    }

    @Test
    void takesTheNextRunWhenStaffMissThisOne() {
        Mission m = order("staffManual", 3);
        platform.person(m.id, Person.STAFF_ABSENT);
        String first = m.relay.ride.key;
        advanceUntil(() -> happened("rideChanged"), "다음 편으로 바꾸지 않음");
        assertNotEquals(first, m.relay.ride.key);
        assertNull(m.relay.ride.agentId);
        platform.person(m.id, Person.NORMAL);
        delivered(m);
    }

    @Test
    void staysAboardUntilThePbvComesBackWhenNobodyUnloads() {
        Mission m = order("staffManual", 3);
        advanceUntil(() -> m.relay.ride.agentId != null, "싣지 못함");
        String pbv = m.relay.ride.agentId;
        platform.person(m.id, Person.STAFF_ABSENT);
        advanceUntil(() -> happened("rideOverrun"), "지나치지 않음");
        assertEquals(pbv, m.relay.ride.agentId);
        platform.person(m.id, Person.NORMAL);
        delivered(m);
    }

    @Test
    void aMismatchAsksWhereTheParcelIs() {
        Mission m = order("staffManual", 3);
        platform.person(m.id, Person.STAFF_FORGETS);
        advanceUntil(() -> m.relay.ride.trouble != null, "이상 상황으로 넘기지 않음");
        assertTrue(happened("handoverMismatch"));
        runsOnTime();
        assertThrows(IllegalArgumentException.class, () -> platform.settleRide(m.id, "nowhere"));
        platform.person(m.id, Person.NORMAL);
        platform.settleRide(m.id, "origin"); // 싣지 않은 것으로 확인함
        assertNull(m.relay.ride.trouble);
        delivered(m);
    }

    @Test
    void anOperatorConfirmsTheParcelIsAboard() {
        Mission m = order("staffManual", 3);
        platform.person(m.id, Person.STAFF_FORGETS);
        advanceUntil(() -> m.relay.ride.trouble != null, "이상 상황으로 넘기지 않음");
        platform.person(m.id, Person.NORMAL);
        platform.settleRide(m.id, "aboard");
        assertNotNull(m.relay.ride.agentId);
        delivered(m);
    }

    @Test
    void aReplacedPbvKeepsTheParcelUntilStaffBringIt() {
        Mission m = order("staffManual", 3);
        advanceUntil(() -> m.relay.ride.agentId != null && fleet.state(m.relay.ride.agentId).x() > 700, "싣지 못함");
        String pbv = m.relay.ride.agentId;
        platform.fault(pbv, true);
        platform.advance(5);
        int no = engine.incidents().open().stream().filter(i -> i.agentId.equals(pbv)).findFirst().orElseThrow().no;
        platform.intervene(no, "run-cancel", null);
        platform.advance(5);
        assertNotNull(m.relay.ride.trouble, log());
        platform.settleRide(m.id, "arrived");
        delivered(m);
    }

    @Test
    void recoveredParcelsEndTheDelivery() {
        Mission m = order("robotBoarding", 3);
        advanceUntil(() -> m.relay.ride.agentId != null && fleet.state(m.relay.ride.agentId).x() > 700, "타지 못함");
        String pbv = m.relay.ride.agentId;
        platform.fault(pbv, true);
        platform.advance(5);
        platform.intervene(engine.incidents().open().stream().filter(i -> i.agentId.equals(pbv)).findFirst().orElseThrow().no, "run-cancel", null);
        platform.advance(5);
        assertNotNull(m.relay.ride.trouble, log());
        platform.settleRide(m.id, "recovered");
        platform.advance(60);
        assertEquals(Result.RECOVERED, m.delivery.result);
        assertTrue(m.state.isFinal());
    }

    @Test
    void aCancelledRunMovesTheParcelToAnother() {
        Mission m = order("staffManual", 3);
        platform.advance(60);
        String key = m.relay.ride.key;
        platform.cancelRun(key, "시험");
        platform.advance(5);
        assertNotEquals(key, m.relay.ride.key);
        delivered(m);
    }

    @Test
    void oneRobotAndLimitedCargoPerRun() {
        Mission a = order("robotBoarding", 3), b = order("robotBoarding", 3);
        platform.advance(5);
        assertNotEquals(a.relay.ride.key, b.relay.ride.key);
        advanceUntil(() -> a.state.isFinal() && b.state.isFinal(), "끝나지 않음");
        Mission c = order("staffManual", 6), d = order("staffManual", 6); // 적재함에는 10kg까지
        platform.advance(5);
        assertNotEquals(c.relay.ride.key, d.relay.ride.key);
        delivered(c);
        delivered(d);
    }

    @Test
    void cancellingAboardWaitsForTheNextStop() {
        Mission m = order("staffManual", 3);
        advanceUntil(() -> m.relay.ride.agentId != null, "싣지 못함");
        platform.cancel(m.id);
        platform.advance(5);
        assertFalse(m.state.isFinal());
        advanceUntil(() -> m.state.isFinal(), "취소하지 않음");
        assertEquals(State.CANCELLED, m.state);
        assertEquals("동쪽 중계거점", m.relay.heldAt);
        assertTrue(happened("parcelLeft"));
        runsOnTime();
    }

    @Test
    void survivesARestartWhileAboard() {
        String id = order("staffManual", 3).id;
        advanceUntil(() -> find(id).relay.ride.agentId != null, "싣지 못함");
        platform.close();
        engine.clear();
        platform.restartForTest();
        delivered(find(id));
    }

    @Test
    void refusesWithoutARunAndReportsBadTrunks() throws Exception {
        until("18:30");
        String why = assertThrows(IllegalArgumentException.class, () -> order("staffManual", 3)).getMessage();
        assertTrue(why.contains("수 있는 편이 없음"), why);
        edit("relay-hubs/relay-demo.yaml", "    stop: T-EAST\n", "");
        platform.reset(TUESDAY.withHour(8));
        assertTrue(platform.configErrors().toString().contains("중계거점 두 곳에 서지 않음"), platform.configErrors().toString());
    }
}
