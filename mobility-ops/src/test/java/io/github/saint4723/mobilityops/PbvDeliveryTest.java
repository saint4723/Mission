package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.saint4723.mobilityops.link.SimulatorLink.Person;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Request;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;

/** 화물 PBV가 사람과 사람 사이의 화물을 나른다. 구획이 여럿이면 한 대에 여러 배송을 함께 싣는다. */
class PbvDeliveryTest extends PlatformTest {
    static final String CARGO = "pbv-cargo";
    static final List<String> ADDED = List.of("YAML/services/pbv-cargo.yaml", "YAML/fleet/pbv-cargo-fleet.yaml", "YAML/assignments/pbv-cargo.yaml");

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        fleet(3, "PBV-31");
    }

    /** 구획이 compartments개인 PBV들만 배정한다 */
    void fleet(int compartments, String... ids) throws Exception {
        write(ADDED.get(0), """
                apiVersion: mission.platform/v1alpha1
                kind: ServiceConfig
                metadata: { id: pbv-cargo, title: PBV 화물 }
                serviceType: pbv-delivery
                hours:
                  - { days: [mon, tue, wed, thu, fri], from: "09:00", to: "18:00" }
                area:
                  - { mapId: demo-map, x: 100, y: 100 }
                  - { mapId: demo-map, x: 2500, y: 100 }
                  - { mapId: demo-map, x: 2500, y: 1800 }
                  - { mapId: demo-map, x: 100, y: 1800 }
                odd: { zones: [road-zone], timeOfDay: [day], weather: [clear] }
                pbvDelivery:
                  maxWeightKg: 30
                  sizes: [S, M]
                  handoverMethods: [pin]
                  handoverWaitMin: 5
                  noStopZones:
                    - id: N1
                      name: 정차 금지
                      area:
                        - { mapId: demo-map, x: 1000, y: 600 }
                        - { mapId: demo-map, x: 1100, y: 600 }
                        - { mapId: demo-map, x: 1100, y: 700 }
                        - { mapId: demo-map, x: 1000, y: 700 }
                """);
        write(ADDED.get(1), """
                apiVersion: mission.platform/v1alpha1
                kind: Fleet
                metadata: { id: pbv-cargo-fleet, title: 화물 차량 }
                sites:
                  - { id: depot-cargo, name: 화물 차고지, kind: depot, location: { mapId: demo-map, x: 600, y: 350 } }
                agents:
                """ + List.of(ids).stream().map(id -> """
                  - id: %s
                    type: pbv
                    name: %s
                    capabilities: [navigate.road, cargo.carry, cargo.lock, cargo.unload]
                    passengerCapacity: 0
                    cargo: { maxWeightKg: 50, sizes: [S, M], temperatures: [ambient], compartments: %d }
                    home: depot-cargo
                    odd: { zones: [road-zone], timeOfDay: [day, night], weather: [clear, rain], maxSpeedKph: 50 }
                """.formatted(id, id, compartments).indent(2)).collect(Collectors.joining()));
        write(ADDED.get(2), """
                apiVersion: mission.platform/v1alpha1
                kind: Assignment
                metadata: { id: pbv-cargo, title: 화물 할당 }
                validFrom: "2027-03-01"
                validTo: "2027-03-31"
                entries:
                  - { service: { kind: pbvDelivery, ref: pbv-cargo }, agents: [%s] }
                """.formatted(String.join(", ", ids)));
        platform.reset(TUESDAY.withHour(10).withMinute(0));
        assertEquals(List.of(), platform.configErrors());
        platform.advance(2);
    }

    static void write(String file, String text) throws Exception {
        Files.writeString(repo.resolve(file), text);
    }

    @AfterEach
    void clean() throws Exception {
        for (String f : ADDED) Files.deleteIfExists(repo.resolve(f));
        copyRepo();
    }

    Mission order(double x, double y, double tx, double ty, double kg) {
        String id = platform.order(new Request(CARGO, null, new Point(x, y), new Point(tx, ty), kg, "S", null, "pin", 120, false));
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    void advanceUntil(BooleanSupplier done, String what) {
        for (int i = 0; i < 4 * 3600 && !done.getAsBoolean(); i++) platform.advance(1);
        assertTrue(done.getAsBoolean(), what + "\n" + log());
    }

    String log() {
        return events.after(0).stream().filter(e -> !e.type().startsWith("trip")).map(e -> e.at() + " " + e.type() + " " + e.missionId() + " " + e.message()).collect(Collectors.joining("\n"));
    }

    static String agent(Mission m) {
        return m.tasks.getFirst().agentId;
    }

    static boolean over(Mission... all) {
        return List.of(all).stream().allMatch(m -> m.state.isFinal());
    }

    @Test
    void carriesFromPersonToPerson() {
        Mission m = order(700, 400, 2200, 1400, 20);
        advanceUntil(() -> over(m), "끝나지 않음");
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        assertEquals(State.COMPLETED, m.state);
        assertEquals(1, m.delivery.compartment);
        assertTrue(m.tasks.stream().noneMatch(t -> t.id.contains("return")), "마친 뒤의 이동은 임무에 넣지 않는다");
        assertTrue(log().contains("PBV-31 거점으로 복귀"), log());
    }

    @Test
    void stopsOutsideNoStopZones() {
        Mission m = order(700, 400, 1050, 610, 5);
        assertTrue(m.delivery.destY < 600, "정차 금지 구역 안에 세움: " + m.delivery.destY);
        platform.change(m.id, "destination", new Point(1050, 690), null, false);
        assertTrue(m.delivery.destY > 700, "정차 금지 구역 안에 세움: " + m.delivery.destY);
        assertThrows(IllegalArgumentException.class, () -> order(700, 400, 3000, 610, 5));
    }

    @Test
    void sharesOneVehicleInSeparateCompartments() {
        Mission a = order(900, 500, 2300, 1500, 20), b = order(1200, 700, 1900, 1200, 20);
        platform.advance(3);
        assertEquals("PBV-31", agent(a));
        assertEquals("PBV-31", agent(b));
        assertNotEquals(a.delivery.compartment, b.delivery.compartment);
        assertEquals(1, List.of(a, b).stream().flatMap(m -> m.tasks.stream()).filter(t -> t.state == TaskState.RUNNING || t.state == TaskState.ASSIGNED).count(), "차량은 한 번에 한 곳으로만 간다");
        advanceUntil(() -> a.delivery.loaded && b.delivery.loaded, "함께 싣지 않음");
        assertNotNull(engine.eta(a));
        assertTrue(engine.eta(b).isBefore(engine.eta(a)), "가까운 곳에 먼저 들러야 함");
        advanceUntil(() -> over(a, b), "끝나지 않음");
        assertEquals(Result.DELIVERED, a.delivery.result, log());
        assertEquals(Result.DELIVERED, b.delivery.result, log());
        assertTrue(b.delivery.finishedAt.isBefore(a.delivery.finishedAt));
        assertEquals(1, events.after(0).stream().filter(e -> e.type().equals("returnHome")).count(), log());
    }

    @Test
    void overweightOrFullVehicleTakesTheNextOneLater() {
        Mission a = order(900, 500, 2300, 1500, 30), b = order(1200, 700, 1900, 1200, 30);
        platform.advance(30);
        assertNull(agent(b), "50kg까지 싣는 차량에 60kg을 실음");
        advanceUntil(() -> over(a, b), "끝나지 않음");
        assertEquals(Result.DELIVERED, b.delivery.result, log());
        assertTrue(a.delivery.finishedAt.isBefore(b.delivery.finishedAt));
    }

    @Test
    void oneCompartmentMeansOneDelivery() throws Exception {
        fleet(1, "PBV-31");
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        platform.advance(30);
        assertNotNull(agent(a));
        assertNull(agent(b));
    }

    @Test
    void anIdleVehicleComesFirst() throws Exception {
        fleet(3, "PBV-31", "PBV-32");
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        platform.advance(3);
        assertNotEquals(agent(a), agent(b));
    }

    @Test
    void cancellingOneLeavesTheOther() {
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        platform.advance(20);
        platform.cancel(a.id);
        assertEquals(State.CANCELLED, a.state);
        advanceUntil(() -> over(b), "끝나지 않음");
        assertEquals(Result.DELIVERED, b.delivery.result, log());
    }

    @Test
    void cancellingAfterLoadingBringsBackOnlyThatParcel() {
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        advanceUntil(() -> a.delivery.loaded && b.delivery.loaded, "함께 싣지 않음");
        platform.advance(20);
        platform.cancel(a.id);
        advanceUntil(() -> over(a, b), "끝나지 않음");
        assertEquals(Result.RETURNED, a.delivery.result, log());
        assertEquals(State.CANCELLED, a.state);
        assertEquals(Result.DELIVERED, b.delivery.result, log());
        assertFalse(b.delivery.finishedAt.isAfter(b.delivery.deadline));
    }

    @Test
    void anAbsentRecipientDoesNotHoldTheOther() {
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        platform.person(b.id, Person.ABSENT);
        advanceUntil(() -> over(a, b), "끝나지 않음");
        assertEquals(Result.DELIVERED, a.delivery.result, log());
        assertEquals(Result.RETURNED, b.delivery.result, log());
        assertTrue(a.delivery.finishedAt.isBefore(b.delivery.finishedAt), "남은 배송을 먼저 하고 되가져간다");
    }

    @Test
    void repairedVehicleCarriesOnWithBoth() {
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        advanceUntil(() -> a.delivery.loaded && b.delivery.loaded, "함께 싣지 않음");
        platform.advance(20);
        platform.fault("PBV-31", true);
        platform.advance(5);
        assertEquals(2, engine.stuckIn("PBV-31").size(), log());
        platform.fault("PBV-31", false);
        advanceUntil(() -> over(a, b), "끝나지 않음");
        assertEquals(Result.DELIVERED, a.delivery.result, log());
        assertEquals(Result.DELIVERED, b.delivery.result, log());
    }

    @Test
    void staffMoveBothParcelsToAnotherVehicle() throws Exception {
        fleet(3, "PBV-31", "PBV-32");
        platform.fault("PBV-32", true);
        platform.advance(2);
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        advanceUntil(() -> a.delivery.loaded && b.delivery.loaded, "함께 싣지 않음");
        platform.advance(20);
        platform.fault("PBV-31", true);
        platform.fault("PBV-32", false);
        platform.advance(5);
        int no = engine.incidents().open().stream().filter(i -> i.agentId.equals("PBV-31")).findFirst().orElseThrow().no;
        platform.intervene(no, "dispatch", "김요원");
        platform.advance(40);
        platform.intervene(no, "transfer", null);
        advanceUntil(() -> over(a, b), "끝나지 않음");
        assertEquals("PBV-32", agent(a));
        assertEquals("PBV-32", agent(b));
        assertEquals(Result.DELIVERED, a.delivery.result, log());
        assertEquals(Result.DELIVERED, b.delivery.result, log());
    }

    @Test
    void staffCollectBothParcels() {
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        advanceUntil(() -> a.delivery.loaded && b.delivery.loaded, "함께 싣지 않음");
        platform.fault("PBV-31", true);
        platform.advance(5);
        int no = engine.incidents().open().getFirst().no;
        platform.intervene(no, "dispatch", "김요원");
        platform.advance(40);
        platform.intervene(no, "collect", null);
        platform.intervene(no, "taken", null);
        platform.advance(3);
        assertEquals(Result.RECOVERED, a.delivery.result, log());
        assertEquals(Result.RECOVERED, b.delivery.result, log());
    }

    @Test
    void survivesARestart() {
        Mission a = order(900, 500, 2300, 1500, 5), b = order(1200, 700, 1900, 1200, 5);
        advanceUntil(() -> a.delivery.loaded, "싣지 않음");
        platform.restartForTest();
        advanceUntil(() -> engine.missions().stream().filter(m -> m.serviceId.equals(CARGO)).allMatch(m -> m.state.isFinal()), "끝나지 않음");
        assertEquals(2, engine.missions().stream().filter(m -> m.serviceId.equals(CARGO) && m.delivery.result == Result.DELIVERED).count(), log());
    }
}
