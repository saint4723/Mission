package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.web.FieldController;
import io.github.saint4723.mobilityops.web.TrackController;

/** 장애와 이상 상황에 관제 관리자와 현장요원이 개입한다. */
class IncidentTest extends PlatformTest {
    @Autowired FieldController field;
    @Autowired TrackController tracks;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
    }

    private Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    private static String robot(Mission m) {
        return m.tasks.getFirst().agentId;
    }

    private String log() {
        return String.join("\n", events.after(0).stream().map(e -> e.at() + " " + e.message()).toList());
    }

    private Incident only() {
        assertEquals(1, engine.incidents().open().size(), log());
        return engine.incidents().open().getFirst();
    }

    private void act(String action, String text) {
        platform.intervene(only().no, action, text);
        platform.advance(2);
    }

    /** 화물을 실은 로봇이 고장 난 배송 */
    private Mission broken(String code) {
        Mission m = loaded();
        platform.fault(robot(m), code);
        assertEquals(robot(m), m.disposeFor);
        return m;
    }

    @Test
    void restartFixesSoftwareAndTheDeliveryGoesOn() {
        Mission m = broken(SimulatorLink.SOFTWARE);
        act("stop", null);
        assertNotNull(only().diagnosis);
        act("restart", null);
        platform.advance(40);
        assertTrue(engine.incidents().open().isEmpty(), log());
        platform.advance(1800);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        assertEquals(State.COMPLETED, m.state);
    }

    @Test
    void restartDoesNotFixHardware() {
        broken(SimulatorLink.HARDWARE);
        act("restart", null);
        platform.advance(40);
        assertFalse(only().restarted);
        assertThrows(IllegalArgumentException.class, () -> act("collect", null)); // 먼저 출동해야 한다
        act("dispatch", "김현장");
        assertNotNull(only().workerToken);
        assertThrows(IllegalArgumentException.class, () -> act("restart", null)); // 사람이 다루는 차량을 원격으로 켜지 않는다
    }

    @Test
    void anotherRobotTakesTheParcelAtTheSite() {
        Mission m = broken(SimulatorLink.HARDWARE);
        String old = robot(m);
        act("dispatch", "김현장");
        act("transfer", null);
        assertNotEquals(old, robot(m), log());
        platform.advance(1200);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        assertFalse(engine.incidents().open().isEmpty());
        act("done", "바퀴를 갈았음");
        platform.advance(5);
        assertTrue(engine.incidents().open().isEmpty(), log());
    }

    @Test
    void parcelStaysWhenNoRobotCanTakeIt() {
        platform.fault("DR-02", true);
        platform.advance(1);
        Mission m = loaded();
        String robot = robot(m);
        platform.fault(robot, SimulatorLink.HARDWARE);
        int no = engine.incidents().open().stream().filter(i -> i.agentId.equals(robot)).findFirst().orElseThrow().no;
        platform.intervene(no, "dispatch", "김현장");
        platform.advance(2);
        platform.intervene(no, "transfer", null);
        platform.advance(11 * 60);
        assertEquals(robot, m.disposeFor, log());
        assertFalse(m.state.isFinal());
        platform.intervene(no, "collect", null);
        platform.intervene(no, "taken", null);
        platform.advance(2);
        assertEquals(Result.RECOVERED, m.delivery.result);
    }

    @Test
    void returnsTheParcelAfterRepair() {
        Mission m = broken(SimulatorLink.SOFTWARE);
        act("return", null);
        act("restart", null);
        platform.advance(1800);
        assertEquals(Result.RETURNED, m.delivery.result, log());
    }

    @Test
    void excludedVehicleGetsNoWorkUntilItIsBroughtBack() {
        platform.fault("DR-01", SimulatorLink.HARDWARE);
        platform.advance(1);
        act("dispatch", "김현장");
        act("exclude", "구동부 교체 필요");
        platform.fault("DR-01", false);
        platform.advance(5);
        assertTrue(engine.busy("DR-01"));
        act("resolve", null);
        platform.advance(2);
        assertTrue(engine.incidents().open().isEmpty(), log());
    }

    @Test
    void incidentSurvivesRestart() {
        Mission m = broken(SimulatorLink.HARDWARE);
        act("dispatch", "김현장");
        String token = only().workerToken;
        platform.close();
        engine.clear();
        platform.restartForTest();
        platform.advance(2);
        assertEquals(token, only().workerToken);
        act("collect", null);
        act("taken", null);
        assertEquals(Result.RECOVERED, find(m.id).delivery.result);
        act("done", null);
        platform.advance(2);
        assertTrue(engine.incidents().open().isEmpty(), log());
    }

    @Test
    void personConfirmsTheHandoverWhenTheSensorDoesNot() {
        Mission m = order();
        platform.person(m.id, SimulatorLink.Person.FORGETS);
        for (int i = 0; i < 1800 && engine.incidents().open().isEmpty(); i++) platform.advance(1);
        Incident i = only();
        assertEquals("handoverMismatch", i.type, log());
        act("settle", null);
        platform.advance(60);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
        assertTrue(engine.incidents().open().isEmpty(), log());
    }

    @Test
    void reportsOpenDoorsAndLeavingTheRoute() {
        Mission m = loaded();
        String robot = robot(m);
        platform.advance(60);
        VehicleState s = fleet.state(robot);
        fleet.onState(new VehicleState(s.agentId(), s.x(), s.y(), s.speedKph(), s.batteryPct(), s.mode(), false, s.orderId(), s.stepIndex(), s.at(), s.ridingIn(), s.contact(),
                new VehicleState.Maintenance(null, null, null, false, true)));
        engine.tick(platform.now());
        assertEquals("unlocked", only().type);
        platform.advance(2);
        assertTrue(engine.incidents().open().isEmpty());
        fleet.onState(new VehicleState(s.agentId(), s.x() + 900, s.y() + 900, s.speedKph(), s.batteryPct(), VehicleState.Mode.MOVING, false, s.orderId(), s.stepIndex(), s.at(), s.ridingIn(), s.contact(), null));
        engine.tick(platform.now());
        assertEquals("offRoute", only().type, log());
    }

    @Test
    void silentVehicleIsReported() {
        Mission m = loaded();
        VehicleState s = fleet.state(robot(m));
        fleet.onState(new VehicleState(s.agentId(), s.x(), s.y(), s.speedKph(), s.batteryPct(), s.mode(), false, s.orderId(), s.stepIndex(), s.at().minusSeconds(60), s.ridingIn(), s.contact(), null));
        engine.tick(platform.now());
        assertEquals("silent", only().type);
        assertNull(only().diagnosis);
    }

    @Test
    void fieldWorkerReportsFromTheirOwnPage() {
        Mission m = broken(SimulatorLink.HARDWARE);
        act("dispatch", "김현장");
        String token = only().workerToken;
        assertEquals("김현장", field.field(token).getBody().worker());
        assertEquals(400, field.act(token, "taken", new FieldController.Report(null)).getStatusCode().value()); // 회수를 지시하지 않았다
        assertEquals(404, field.act(token, "restart", new FieldController.Report(null)).getStatusCode().value());
        assertEquals(404, field.act("x", "done", new FieldController.Report(null)).getStatusCode().value());
        assertEquals(200, field.act(token, "done", new FieldController.Report("선을 다시 꽂음")).getStatusCode().value());
        platform.advance(3);
        assertEquals(404, field.field(token).getStatusCode().value());
        platform.advance(1800);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    private Mission riding() {
        Mission m = find(platform.call(new CallPlanner.Request("drt-sejong-north", new Point(1500, 900), new Point(400, 700), 2, null)));
        for (int i = 0; i < 1800 && !m.call.onboard; i++) platform.advance(1);
        platform.advance(40);
        platform.fault(robot(m), SimulatorLink.SOFTWARE);
        assertTrue(m.call.stranded, log());
        return m;
    }

    @Test
    void passengerWaitsForTheRepair() {
        Mission m = riding();
        String car = robot(m);
        assertEquals(3, tracks.track(m.call.token).getBody().choices().size());
        tracks.choose(m.call.token, new TrackController.Chosen(Mission.Choice.CONTINUE));
        act("stay", null);
        platform.advance(15 * 60); // 기다리기로 했으므로 다른 차량을 보내지 않는다
        assertEquals(car, robot(m), log());
        act("restart", null);
        platform.advance(1800);
        assertEquals(Result.DELIVERED, m.call.result, log());
    }

    @Test
    void passengerGetsOffWhereTheVehicleBroke() {
        Mission m = riding();
        assertEquals(200, tracks.choose(m.call.token, new TrackController.Chosen(Mission.Choice.ALIGHT)).getStatusCode().value());
        platform.advance(2);
        assertEquals(Result.ALIGHTED, m.call.result);
        assertTrue(m.state.isFinal());
        assertEquals("중간에 내림", tracks.track(m.call.token).getBody().status());
    }

    private Mission order() {
        return find(platform.order(new DeliveryPlanner.Request("robot-naseong", "base-naseong", null, new Point(640, 410), 2.0, "S", null, "pin", 60, false)));
    }

    private Mission loaded() {
        Mission m = order();
        for (int i = 0; i < 900 && !(m.delivery.loaded && m.tasks.stream().anyMatch(t -> t.state == Mission.TaskState.RUNNING && t.steps.get(t.progress).type() == Step.Type.MOVE)); i++) platform.advance(1);
        assertTrue(m.delivery.loaded, log());
        return m;
    }
}
