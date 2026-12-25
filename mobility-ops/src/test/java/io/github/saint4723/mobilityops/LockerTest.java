package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.link.SimulatorLink.Person;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Contact.Phase;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.TemplateExpander;
import io.github.saint4723.mobilityops.web.TrackController;

/** 무인보관함에 맡기고 찾는 배송: 칸 배정, 두 장치의 인계, 접점 변경, 취소, 기한, 회수를 확인한다. */
class LockerTest extends PlatformTest {
    private static final String NORTH = "LK-NORTH", EAST = "LK-EAST", ROBOT = "LK-ROBOT";
    private static final Point DOOR = new Point(640, 410);

    @Autowired TrackController tracks;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    private Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    /** from이나 to가 없으면 문 앞이다 */
    private Mission send(String from, String to) {
        return find(platform.order(new DeliveryPlanner.Request("robot-naseong", null, from == null ? new Point(300, 300) : null, to == null ? DOOR : null, 1.0, "S", "ambient", "pin", 60, false, from, to)));
    }

    private void until(BooleanSupplier done, int sec) {
        for (int i = 0; i < sec && !done.getAsBoolean(); i++) platform.advance(1);
        assertTrue(done.getAsBoolean());
    }

    private void finish(Mission m) {
        until(() -> m.state.isFinal(), 7200);
    }

    private boolean told(Mission m, String text) {
        return tracks.track(m.request().token).getBody().messages().stream().anyMatch(x -> x.text().contains(text));
    }

    private Phase phase(Mission m, String key) {
        return m.contacts.get(key).phase;
    }

    private void noRobots() {
        fleet.agents().stream().filter(a -> a.id().startsWith("DR-")).forEach(a -> platform.fault(a.id(), true));
    }

    @Test
    void goesFromLockerToLocker() {
        Mission m = send(NORTH, EAST);
        assertTrue(told(m, "북쪽 무인보관함 1번 칸을 잡아 두었습니다"));
        assertNull(m.contacts.get(TemplateExpander.PICKUP));
        platform.advance(60);
        assertNull(m.tasks.getFirst().agentId); // 넣기 전에는 로봇을 보내지 않는다
        assertEquals(State.PLANNED, m.state);
        Instant before = m.delivery.deadline;
        until(() -> m.delivery.from.full, 600);
        assertTrue(m.delivery.deadline.isAfter(before)); // 기한은 넣은 때부터 센다
        until(() -> m.delivery.loaded, 3600);
        until(() -> !m.delivery.from.held, 60); // 닫힌 뒤에 비운다
        assertEquals("두 장치의 감지", m.contacts.get(Lockers.TO_ROBOT).declaredBy);
        until(() -> m.delivery.to.full, 3600);
        assertNull(m.delivery.result); // 꺼내야 전달이 끝난다
        until(() -> told(m, "동쪽 무인보관함 1번 칸에 물품이 도착함"), 60);
        var shown = tracks.track(m.delivery.recipientToken).getBody();
        assertEquals(1, shown.codes().size());
        assertTrue(shown.codes().getFirst().title().contains("동쪽 무인보관함 1번 칸"));
        finish(m);
        assertEquals(State.COMPLETED, m.state);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertFalse(m.delivery.to.held);
    }

    @Test
    void robotLedLockerNeedsOneCommand() {
        Mission m = send(ROBOT, null);
        assertTrue(m.delivery.from.robotLed);
        until(() -> m.delivery.loaded, 3600);
        assertEquals("로봇의 인계 결과", m.contacts.get(Lockers.TO_ROBOT).declaredBy);
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void refusesWhenNoCellIsFree() {
        send(NORTH, null);
        send(NORTH, null);
        assertEquals("북쪽 무인보관함에 지금 넣을 수 있는 빈 칸이 없습니다. 다른 보관함이나 문 앞을 골라 주세요", assertThrows(IllegalArgumentException.class, () -> send(NORTH, null)).getMessage()); // 남은 칸은 냉장이다
        assertEquals(List.of(ROBOT, EAST), platform.lockerOffers("robot-naseong", "S", "ambient", 500, 200).stream().map(Lockers.Offer::id).toList());
        assertThrows(IllegalArgumentException.class, () -> send("LK-WEST", null)); // 이 서비스의 보관함이 아니다
        assertThrows(IllegalArgumentException.class, () -> send(EAST, EAST));
    }

    @Test
    void givesUpWhenNothingIsPutIn() {
        Mission m = send(NORTH, null);
        platform.person(m.id, Person.SENDER_ABSENT);
        until(() -> m.state.isFinal(), 3700);
        assertEquals(State.CANCELLED, m.state);
        assertTrue(engine.lockers().used().isEmpty());
    }

    @Test
    void keepsLookingForARobotAfterTheDeposit() {
        noRobots();
        Mission m = send(NORTH, null);
        until(() -> m.delivery.from.full, 600);
        until(() -> told(m, "배차가 늦어지고 있습니다"), 600);
        platform.advance(4000); // 기한이 지나도 끝내지 않는다
        assertFalse(m.state.isFinal());
        platform.fault("DR-01", false);
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void looksAgainWhenTheComingRobotBreaks() {
        Mission m = send(NORTH, null);
        until(() -> m.tasks.getFirst().agentId != null, 900);
        noRobots();
        until(() -> m.tasks.getFirst().agentId == null, 1200);
        assertNull(m.delivery.result);
        until(() -> m.rules.isEmpty(), 60);
        platform.fault("DR-01", false);
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void deliveryStandsWhenTheRobotBreaksAfterStoring() {
        Mission m = send(null, EAST);
        until(() -> m.delivery.to.full && phase(m, Lockers.FROM_ROBOT) == Phase.DONE, 3600);
        platform.fault(m.tasks.getLast().agentId, true);
        finish(m);
        assertEquals(State.COMPLETED, m.state);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void cancelBeforeAndAfterTheDeposit() {
        Mission early = send(NORTH, null);
        platform.cancelByCustomer(early.id);
        assertEquals(State.CANCELLED, early.state);

        Mission m = send(NORTH, null);
        String code = m.contacts.get(Lockers.DEPOSIT).code;
        until(() -> phase(m, Lockers.DEPOSIT) == Phase.DONE, 600);
        platform.cancelByCustomer(m.id);
        assertEquals(code, m.contacts.get(Lockers.TAKE_BACK).code);
        assertFalse(m.state.isFinal());
        assertFalse(tracks.track(m.delivery.token).getBody().cancellable());
        finish(m);
        assertEquals(State.CANCELLED, m.state);
        assertEquals(Result.RETURNED, m.delivery.result);
    }

    @Test
    void cancelOnTheWayReturnsToTheSendingLocker() {
        Mission m = send(NORTH, EAST);
        until(() -> phase(m, Lockers.TO_ROBOT) == Phase.DONE, 3600);
        platform.advance(5);
        platform.cancelByCustomer(m.id);
        assertFalse(m.delivery.to.held); // 받을 칸은 바로 비운다
        until(() -> m.delivery.back != null && m.delivery.back.full, 3600);
        assertEquals(NORTH, m.delivery.back.locker);
        finish(m);
        assertEquals(State.CANCELLED, m.state);
        assertEquals(Result.RETURNED, m.delivery.result);
    }

    @Test
    void staffRecoversWhatWasCancelledInTheReceivingLocker() {
        Mission m = send(null, EAST);
        until(() -> m.contacts.containsKey(Lockers.COLLECT) && phase(m, Lockers.FROM_ROBOT) == Phase.DONE, 3600);
        platform.cancelByCustomer(m.id);
        assertFalse(m.contacts.containsKey(Lockers.COLLECT));
        assertTrue(events.openAlerts().stream().anyMatch(e -> e.type().equals("lockerRecovery")));
        finish(m);
        assertEquals(State.CANCELLED, m.state);
        assertEquals(Result.RECOVERED, m.delivery.result);
    }

    @Test
    void staffRecoversWhatIsNotCollectedInTime() {
        Mission m = send(null, EAST);
        platform.person(m.id, Person.ABSENT);
        until(() -> m.delivery.to.full, 3600);
        assertEquals(Duration.ofHours(12), Duration.between(engineNow(), m.delivery.to.keepUntil)); // 서비스가 정한 보관 시간
        m.delivery.to.keepUntil = engineNow().plus(Duration.ofMinutes(50));
        until(() -> told(m, "지나면 현장요원이 회수합니다"), 5);
        until(() -> m.contacts.containsKey(Lockers.RECOVER), 3100);
        assertTrue(m.delivery.noShow);
        finish(m);
        assertEquals(Result.RECOVERED, m.delivery.result);
    }

    private Instant engineNow() {
        return platform.now();
    }

    @Test
    void changesBetweenDoorAndLocker() {
        Mission m = send(NORTH, null);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "destination", null, NORTH, false)); // 보내는 보관함이다
        platform.change(m.id, "destination", null, EAST, false);
        assertEquals(EAST, m.delivery.to.locker);
        assertFalse(m.contacts.containsKey(TemplateExpander.DESTINATION));
        platform.change(m.id, "pickup", new Point(300, 300), false); // 로봇이 바로 간다
        assertNull(m.delivery.from);
        assertFalse(m.contacts.containsKey(Lockers.DEPOSIT));
        until(() -> m.tasks.getFirst().agentId != null, 5);
        platform.change(m.id, "pickup", null, ROBOT, false); // 다시 보관함으로 바꾸면 로봇을 놓아준다
        assertNull(m.tasks.getFirst().agentId);
        until(() -> m.delivery.loaded && phase(m, Lockers.TO_ROBOT) == Phase.DONE, 7200);
        assertFalse(io.github.saint4723.mobilityops.engine.MissionEngine.canChange(m, "pickup"));
        platform.advance(5);
        platform.change(m.id, "destination", DOOR, false); // 가는 길에 문 앞으로
        assertNull(m.delivery.to);
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertEquals(DOOR.x(), m.delivery.destX);
    }

    @Test
    void doorPickupNeedsAFreeRobot() {
        Mission m = send(NORTH, null);
        noRobots();
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "pickup", new Point(300, 300), false));
        assertNotNull(m.delivery.from);
        assertEquals(Phase.WAITING, phase(m, Lockers.DEPOSIT));
    }

    @Test
    void changingToAFullLockerIsRefused() {
        Mission m = send(null, null);
        send(null, ROBOT);
        send(null, ROBOT);
        assertThrows(IllegalArgumentException.class, () -> platform.change(m.id, "destination", null, ROBOT, false));
        assertNotNull(m.contacts.get(TemplateExpander.DESTINATION));
    }

    @Test
    void operatorSettlesAnUnprovenHandover() {
        Mission m = send(null, EAST);
        platform.person(m.id, Person.FORGETS);
        until(() -> m.contacts.containsKey(Lockers.COLLECT) && phase(m, Lockers.COLLECT) == Phase.DECLARED, 5000);
        until(() -> m.contacts.get(Lockers.COLLECT).escalated, 300);
        assertNull(m.delivery.result);
        platform.settleLocker(m.id);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void survivesRestartAtEveryStage() {
        Mission m = send(NORTH, EAST);
        until(() -> phase(m, Lockers.DEPOSIT) == Phase.OPEN, 600);
        for (String stage : List.of("deposit", "dock", "drop", "collect")) {
            platform.restartForTest();
            Mission n = find(m.id);
            switch (stage) {
                case "deposit" -> until(() -> n.contacts.get(Lockers.TO_ROBOT).phase == Phase.OPEN, 3600);
                case "dock" -> until(() -> n.contacts.get(Lockers.FROM_ROBOT).phase == Phase.CONFIRMED, 3600);
                case "drop" -> until(() -> n.contacts.containsKey(Lockers.COLLECT) && phase(n, Lockers.COLLECT) == Phase.CONFIRMED, 3600);
                default -> finish(n);
            }
        }
        assertEquals(Result.DELIVERED, find(m.id).delivery.result);
    }
}
