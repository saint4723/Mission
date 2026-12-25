package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Order;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.State;
import io.github.saint4723.mobilityops.mission.Mission.StoreOrder.OrderState;
import io.github.saint4723.mobilityops.web.StoreController;
import io.github.saint4723.mobilityops.web.StoreController.Answer;
import io.github.saint4723.mobilityops.web.StoreController.OrderView;
import io.github.saint4723.mobilityops.web.TrackController;

/** 가맹점 배달: 가게의 승인과 거절, 조리가 끝날 때에 맞춘 배차, 늦어지는 배차, 다른 가게 물품을 함께 받기를 확인한다. */
class StoreOrderTest extends PlatformTest {
    @Autowired StoreController stores;
    @Autowired TrackController tracks;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        assertEquals(List.of(), platform.configErrors());
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    Mission buy() {
        return find(platform.order(new Order("robot-naseong", "snack", "김밥 두 줄", new Point(600, 400), "pin", false)));
    }

    String key(String store) {
        return platform.shops().stream().filter(s -> s.id().equals(store)).findFirst().orElseThrow().token();
    }

    List<OrderView> seen(String store) {
        return stores.store(key(store)).getBody().orders();
    }

    void answer(String store, String action, Mission m, int no, Integer cook, String reason) {
        var r = stores.act(key(store), action, new Answer(m.id, no, cook, reason));
        assertEquals(200, r.getStatusCode().value(), String.valueOf(r.getBody()));
    }

    void finish(Mission m) {
        for (int i = 0; i < 7200 && !m.state.isFinal(); i++) platform.advance(1);
        assertTrue(m.state.isFinal(), m.state.toString());
    }

    boolean told(Mission m, String text) {
        return tracks.track(m.delivery.token).getBody().messages().stream().anyMatch(x -> x.text().contains(text));
    }

    static String robot(Mission m) {
        return m.tasks.getFirst().agentId;
    }

    @Test
    void theRobotComesWhenTheFoodIsReady() {
        Mission m = buy();
        platform.advance(120);
        assertNull(robot(m)); // 가게가 받아들이기 전에는 보내지 않는다
        assertEquals("가게의 답을 기다리는 중", tracks.track(m.delivery.token).getBody().status());
        assertEquals("김밥 두 줄", seen("snack").getFirst().items());
        assertEquals(List.of(), seen("cafe")); // 다른 가게에는 보이지 않는다
        answer("snack", "accept", m, 0, 12, null);
        platform.advance(60);
        assertNull(robot(m)); // 지금 가면 너무 이르다
        assertEquals("가게에서 준비하는 중", tracks.track(m.delivery.token).getBody().status());
        while (m.contacts.get("pickup").phase == Mission.Contact.Phase.WAITING) platform.advance(1);
        assertTrue(Math.abs(Duration.between(m.delivery.order.readyAt, m.contacts.get("pickup").arrivedAt).toSeconds()) < 90, m.delivery.order.readyAt + " " + m.contacts.get("pickup").arrivedAt);
        assertEquals(m.contacts.get("pickup").code, seen("snack").getFirst().code());
        assertTrue(tracks.track(m.delivery.token).getBody().codes().stream().noneMatch(c -> c.key().equals("pickup"))); // 싣는 코드는 가게만 본다
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertEquals("로봇에 실음", seen("snack").getFirst().note());
        assertTrue(events.openAlerts().isEmpty(), events.openAlerts().toString());
    }

    @Test
    void aRefusedOrderEndsWithTheReason() {
        Mission m = buy();
        answer("snack", "reject", m, 0, null, "재료 소진");
        assertEquals(State.CANCELLED, m.state);
        assertTrue(told(m, "재료 소진"));
        assertEquals("가게가 주문을 받지 못함", tracks.track(m.delivery.token).getBody().status());
        assertEquals(400, stores.act(key("snack"), "accept", new Answer(m.id, 0, 5, null)).getStatusCode().value());
    }

    @Test
    void theStoreSeesACancellation() {
        Mission m = buy();
        platform.cancelByCustomer(m.id);
        assertEquals(State.CANCELLED, m.state);
        assertEquals("고객이 취소함", seen("snack").getFirst().note());
    }

    @Test
    void anUnansweredOrderCallsTheOperator() {
        Mission m = buy();
        platform.advance(290);
        assertTrue(events.openAlerts().isEmpty());
        platform.advance(20);
        assertEquals(1, events.openAlerts().stream().filter(a -> a.type().equals("storeNoAnswer")).count());
        assertFalse(m.state.isFinal());
    }

    @Test
    void anAcceptedOrderIsNeverRefusedForLackOfRobots() {
        platform.fault("DR-01", true);
        platform.fault("DR-02", true);
        Mission m = buy();
        answer("snack", "accept", m, 0, 0, null);
        platform.advance(360);
        assertTrue(told(m, "배차가 늦어지고"));
        platform.advance(2 * 3600);
        assertFalse(m.state.isFinal()); // 기한이 지나도 끝내지 않는다
        platform.fault("DR-01", false);
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
    }

    @Test
    void otherStoresCannotAnswer() {
        Mission m = buy();
        assertEquals(404, stores.act(key("cafe"), "accept", new Answer(m.id, 0, 5, null)).getStatusCode().value());
        assertEquals(404, stores.act("nonsense", "accept", new Answer(m.id, 0, 5, null)).getStatusCode().value());
        assertEquals(OrderState.REQUESTED, m.delivery.order.state);
    }

    /** 싣고 받는 곳으로 가는 중인 배달 */
    Mission onTheWay() {
        Mission m = buy();
        answer("snack", "accept", m, 0, 0, null);
        for (int i = 0; i < 3600 && !m.delivery.loaded; i++) platform.advance(1);
        return m;
    }

    @Test
    void anotherStoreJoinsTheSameRobot() {
        Mission m = onTheWay();
        assertEquals(2, tracks.track(m.delivery.token).getBody().shops().size());
        var q = platform.quote(m.id, "cafe");
        assertNull(q.refusal());
        assertNotNull(q.joined());
        assertNotNull(q.separate());
        assertNull(platform.orderMore(m.id, "cafe", "커피 한 잔", true));
        answer("cafe", "accept", m, 1, 1, null);
        assertTrue(told(m, "함께 가져다드립니다"));
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertTrue(m.delivery.joined.getFirst().loaded);
        assertEquals("로봇에 실음", seen("cafe").getFirst().note());
        assertEquals(1, events.after(0).stream().filter(e -> e.type().equals("parcelDelivered")).count());
        assertTrue(Math.abs(Duration.between(q.joined(), m.delivery.finishedAt).toSeconds()) < 240, q.joined() + " " + m.delivery.finishedAt);
    }

    @Test
    void aRefusedOrCancelledExtraLeavesTheDeliveryAlone() {
        Mission m = onTheWay();
        platform.orderMore(m.id, "cafe", "커피", true);
        platform.cancelJoined(m.id, 1);
        platform.orderMore(m.id, "cafe", "차", true);
        answer("cafe", "reject", m, 2, null, "영업 종료");
        finish(m);
        assertEquals(Result.DELIVERED, m.delivery.result);
        assertFalse(happened("parcelJoined"));
    }

    @Test
    void acceptedTooLateBecomesItsOwnDelivery() {
        Mission m = onTheWay();
        platform.orderMore(m.id, "cafe", "커피", true);
        while (m.contacts.get("destination").phase == Mission.Contact.Phase.WAITING) platform.advance(1);
        answer("cafe", "accept", m, 1, 3, null);
        String token = tracks.track(m.delivery.token).getBody().orders().get(1).moved();
        Mission extra = engine.missions().stream().filter(x -> x.delivery != null && x.delivery.token.equals(token)).findFirst().orElseThrow();
        assertEquals(OrderState.ACCEPTED, extra.delivery.order.state);
        finish(m);
        finish(extra);
        assertEquals(Result.DELIVERED, extra.delivery.result);
    }

    @Test
    void separateOrderIsANewDelivery() {
        Mission m = onTheWay();
        String token = platform.orderMore(m.id, "cafe", "커피", false);
        assertNotNull(token);
        assertEquals(List.of(), m.delivery.joined);
    }

    @Test
    void cancellingAfterLoadingBringsItBackToTheStore() {
        Mission m = onTheWay();
        platform.advance(60);
        platform.cancelByCustomer(m.id);
        platform.advance(5);
        assertTrue(seen("snack").getFirst().returning());
        assertEquals(m.contacts.get("return").code, seen("snack").getFirst().code());
        finish(m);
        assertEquals(Result.RETURNED, m.delivery.result);
        assertEquals(EventLog.Level.INFO, events.after(0).stream().filter(e -> e.type().equals("customerCancel")).findFirst().orElseThrow().level());
    }
}
