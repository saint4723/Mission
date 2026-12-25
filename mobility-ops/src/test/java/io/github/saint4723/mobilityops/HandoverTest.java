package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.link.Order;
import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.link.SimulatorLink.Person;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Contact;
import io.github.saint4723.mobilityops.mission.Mission.Contact.Phase;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.web.TrackController;
import io.github.saint4723.mobilityops.web.TrackController.Code;
import io.github.saint4723.mobilityops.web.TrackController.Track;

/** 사람 확인, 여닫기, 선언과 실증, 인계 확정 */
class HandoverTest extends PlatformTest {
    @Autowired TrackController tracks;
    @Autowired SimulatorLink sim;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    Mission deliver(String method, boolean absent) {
        return find(platform.order(new DeliveryPlanner.Request("robot-naseong", "base-naseong", null, new Point(600, 400), 1.0, "S", "ambient", method, 60, absent)));
    }

    void until(Contact c, Phase p) {
        for (int i = 0; i < 7200 && c.phase != p; i++) platform.advance(1);
        assertEquals(p, c.phase, log());
    }

    void finish(Mission m) {
        for (int i = 0; i < 7200 && !m.state.isFinal(); i++) platform.advance(1);
        assertTrue(m.state.isFinal(), log());
    }

    String log() {
        return String.join("\n", events.after(0).stream().map(e -> e.at() + " " + e.level() + " " + e.message()).toList());
    }

    long count(Mission m, String type, EventLog.Level level) {
        return events.after(0).stream().filter(e -> m.id.equals(e.missionId()) && e.type().equals(type) && e.level() == level).count();
    }

    Track track(String token) {
        return tracks.track(token).getBody();
    }

    @Test
    void eachMeetingHasItsOwnCodeAndFollowsTheSteps() {
        Mission m = deliver("pin", false);
        Contact pickup = m.contacts.get("pickup"), dest = m.contacts.get("destination");
        assertTrue(pickup.code.matches("\\d{6}") && dest.code.matches("\\d{6}"));
        until(dest, Phase.OPENING);
        assertNull(dest.openedAt);
        until(dest, Phase.CONFIRMED);
        assertEquals(Result.DELIVERED, m.delivery.result); // 확정하면 화물은 받는 사람의 것이다
        assertTrue(m.request().token.length() > 10 && track(m.request().token).messages().stream().noneMatch(x -> x.text().equals("전달 완료"))); // 알림은 문이 닫힌 뒤
        until(dest, Phase.DONE);
        assertTrue(track(m.request().token).messages().stream().anyMatch(x -> x.text().equals("전달 완료")));
        assertTrue(!dest.arrivedAt.isAfter(dest.openedAt) && !dest.openedAt.isAfter(dest.declaredAt) && !dest.declaredAt.isAfter(dest.confirmedAt) && dest.confirmedAt.isBefore(dest.doneAt));
        assertEquals("로봇 버튼", dest.declaredBy);
        assertEquals(2, count(m, "handoverConfirmed", EventLog.Level.INFO));
    }

    @Test
    void theDoorOpensOnlyForTheRightCode() {
        Mission m = deliver("qr", true);
        Contact dest = m.contacts.get("destination");
        until(dest, Phase.ARRIVED);
        String agent = m.tasks.getFirst().agentId;
        for (int i = 0; i < 5; i++) {
            assertFalse(sim.enter(agent, "000000"));
            platform.advance(1);
        }
        assertEquals(4, count(m, "authFailed", EventLog.Level.WARN));
        assertEquals(1, count(m, "authFailed", EventLog.Level.ALERT));
        assertFalse(sim.enter(agent, m.contacts.get("pickup").code)); // 다른 접점의 코드
        assertEquals(Phase.ARRIVED, dest.phase);
        assertTrue(sim.enter(agent, dest.code));
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result, log());
    }

    @Test
    void theVehicleNeverGetsTheCodeItself() {
        Order.Proof p = Order.Proof.of("pin", "m/destination/", "123456");
        assertFalse(p.toString().contains("123456"));
        assertTrue(p.matches("123456"));
        assertFalse(p.matches("123457"));
        assertFalse(p.matches(null));
    }

    @Test
    void theRecipientSeesOnlyTheirCode() {
        Mission m = deliver("pin", false);
        Track mine = track(m.request().token), theirs = track(m.delivery.recipientToken);
        assertEquals(List.of("pickup", "destination"), mine.codes().stream().map(Code::key).toList());
        assertEquals(m.delivery.recipientToken, mine.recipient());
        assertEquals(List.of("destination"), theirs.codes().stream().map(Code::key).toList());
        assertNull(theirs.recipient());
        assertFalse(theirs.cancellable());
        assertEquals(404, tracks.cancel(m.delivery.recipientToken, Map.of()).getStatusCode().value());
        assertEquals(404, tracks.declare(m.delivery.recipientToken, new TrackController.Declaration("pickup")).getStatusCode().value());
        assertEquals(400, tracks.declare(m.delivery.recipientToken, new TrackController.Declaration("destination")).getStatusCode().value()); // 아직 문이 열리지 않음
        until(m.contacts.get("destination"), Phase.OPEN);
        assertEquals(200, tracks.declare(m.delivery.recipientToken, new TrackController.Declaration("destination")).getStatusCode().value());
        finish(m);
        assertEquals("고객 화면", m.contacts.get("destination").declaredBy);
        assertEquals(0, count(m, "handoverMismatch", EventLog.Level.WARN)); // 옮기는 중에 눌러도 잠시 기다린다
    }

    @Test
    void sayingDoneWithoutTakingItKeepsTheBoxOpen() {
        Mission m = deliver("pin", false);
        platform.person(m.id, Person.FORGETS);
        Contact dest = m.contacts.get("destination");
        until(dest, Phase.DECLARED);
        platform.advance(60);
        assertEquals(Phase.DECLARED, dest.phase);
        assertNull(m.delivery.result);
        assertEquals(1, count(m, "handoverMismatch", EventLog.Level.WARN));
        assertEquals(0, count(m, "handoverMismatch", EventLog.Level.ALERT));
        platform.advance(150);
        assertEquals(1, count(m, "handoverMismatch", EventLog.Level.ALERT));
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void theRobotStaysUntilTheBoxIsShut() {
        Mission m = deliver("pin", false);
        platform.person(m.id, Person.LEAVES_OPEN);
        Contact dest = m.contacts.get("destination");
        until(dest, Phase.CONFIRMED);
        var at = fleet.state(m.tasks.getFirst().agentId);
        platform.advance(200);
        assertEquals(Phase.CONFIRMED, dest.phase);
        assertEquals(at.x(), fleet.state(m.tasks.getFirst().agentId).x());
        assertEquals(1, count(m, "doorNotClosed", EventLog.Level.WARN));
        assertEquals(1, count(m, "doorNotClosed", EventLog.Level.ALERT));
        finish(m);
        assertEquals(Phase.DONE, dest.phase);
    }

    @Test
    void aRestartDuringAMeetingLosesNothing() {
        Mission m = deliver("pin", false);
        platform.person(m.id, Person.LEAVES_OPEN);
        until(m.contacts.get("destination"), Phase.CONFIRMED);
        platform.advance(3);
        platform.restartForTest();
        Mission back = find(m.id);
        assertEquals(m.contacts.get("destination").code, back.contacts.get("destination").code);
        finish(back);
        assertEquals(Result.DELIVERED, back.delivery.result);
        assertEquals(1, count(back, "parcelDelivered", EventLog.Level.INFO), log());
    }

    @Test
    void passengersShowACodeToBoardAndToAlight() {
        Mission m = find(platform.call(new CallPlanner.Request("drt-sejong-north", new Point(1500, 900), new Point(400, 700), 2, null)));
        assertNotEquals(m.contacts.get("boarding"), m.contacts.get("alighting"));
        assertEquals(List.of("boarding"), track(m.request().token).codes().stream().map(Code::key).toList());
        until(m.contacts.get("boarding"), Phase.DONE);
        assertEquals(List.of("alighting"), track(m.request().token).codes().stream().map(Code::key).toList());
        finish(m);
        assertEquals("차량 버튼", m.contacts.get("alighting").declaredBy);
        assertTrue(m.tasks.stream().flatMap(t -> t.steps.stream()).noneMatch(s -> s.type().name().endsWith("_DOOR"))); // 문은 명령으로만 연다
    }

    @Test
    void anotherCarChecksThePassengersAgainWithTheSameCode() {
        Mission m = find(platform.call(new CallPlanner.Request("drt-sejong-north", new Point(1500, 900), new Point(400, 700), 2, null)));
        Contact board = m.contacts.get("boarding");
        String code = board.code;
        until(board, Phase.CONFIRMED);
        String broken = m.tasks.getFirst().agentId;
        platform.fault(broken, true);
        finish(m);
        assertNotEquals(broken, m.tasks.getFirst().agentId, log());
        assertEquals(code, m.contacts.get("boarding").code);
        assertEquals(Result.DELIVERED, m.call.result, log());
        assertEquals(2, count(m, "authenticated", EventLog.Level.INFO) - 1);
    }

    // ---------- 대기 초과와 취소 ----------

    @Test
    void someoneOnTheWayGetsMoreTimeOnce() {
        Mission m = deliver("pin", true);
        Contact dest = m.contacts.get("destination");
        until(dest, Phase.ARRIVED);
        var first = dest.waitUntil;
        assertEquals(first, dest.arrivedAt.plusSeconds(600));
        assertTrue(track(m.delivery.recipientToken).codes().getFirst().canCome());
        assertEquals(200, tracks.coming(m.delivery.recipientToken, new TrackController.Declaration("destination")).getStatusCode().value());
        assertFalse(track(m.delivery.recipientToken).codes().getFirst().canCome());
        platform.advance(610);
        assertEquals(first.plusSeconds(300), dest.waitUntil, log());
        assertFalse(m.delivery.noShow);
        platform.advance(300);
        assertTrue(m.delivery.noShow, log());
        finish(m);
        assertEquals(Result.RETURNED, m.delivery.result);
        assertEquals(Mission.State.COMPLETED, m.state);
    }

    @Test
    void theOperatorCanMakeItWaitLonger() {
        Mission m = deliver("pin", true);
        assertThrows(IllegalArgumentException.class, () -> platform.extendWait(m.id));
        Contact dest = m.contacts.get("destination");
        until(dest, Phase.ARRIVED);
        var first = dest.waitUntil;
        platform.extendWait(m.id);
        platform.extendWait(m.id);
        assertEquals(first.plusSeconds(600), dest.waitUntil);
        platform.restartForTest();
        assertEquals(first.plusSeconds(600), find(m.id).contacts.get("destination").waitUntil);
    }

    @Test
    void nobodyToLoadEndsTheMission() {
        Mission m = deliver("pin", false);
        platform.person(m.id, Person.SENDER_ABSENT);
        finish(m);
        assertEquals(Result.NO_SHOW, m.delivery.result, log());
        assertEquals(Mission.State.COMPLETED, m.state);
        assertFalse(m.delivery.loaded);
        assertEquals("화물을 받지 못해 끝남", track(m.request().token).status());
        assertEquals(1, count(m, "senderNoShow", EventLog.Level.WARN));
        assertFalse(engine.busy("DR-01"));
    }

    @Test
    void cancellingWhileLoadingWaitsAndThenBringsItBack() {
        Mission m = deliver("pin", false);
        until(m.contacts.get("pickup"), Phase.OPEN);
        platform.cancelByCustomer(m.id);
        assertNull(m.delivery.result);
        assertFalse(track(m.request().token).cancellable());
        until(m.contacts.get("pickup"), Phase.DONE);
        platform.advance(2);
        assertTrue(m.cancelled, log());
        finish(m);
        assertEquals(Mission.State.CANCELLED, m.state);
        assertEquals(Result.RETURNED, m.delivery.result);
        assertTrue(events.after(0).stream().anyMatch(e -> e.type().equals("customerCancel") && e.message().contains("화물을 실은 뒤")), log());
    }

    @Test
    void cancellingDuringTheLastHandoverIsTooLate() {
        Mission m = deliver("pin", false);
        until(m.contacts.get("destination"), Phase.OPEN);
        platform.cancelByCustomer(m.id);
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertEquals(Mission.State.COMPLETED, m.state);
        assertEquals(1, count(m, "cancelRefused", EventLog.Level.INFO));
        assertTrue(track(m.request().token).messages().stream().anyMatch(x -> x.text().contains("취소하지 못했습니다")));
    }

    @Test
    void cancellingWhileBoardingIsTooLateOnceTheyAreIn() {
        Mission m = find(platform.call(new CallPlanner.Request("drt-sejong-north", new Point(1500, 900), new Point(400, 700), 2, null)));
        until(m.contacts.get("boarding"), Phase.OPEN);
        platform.cancelByCustomer(m.id);
        finish(m);
        assertEquals(Result.DELIVERED, m.call.result);
        assertEquals(1, count(m, "cancelRefused", EventLog.Level.INFO));
    }
}
