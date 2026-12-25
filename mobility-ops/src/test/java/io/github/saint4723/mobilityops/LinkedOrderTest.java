package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.PlatformService.Proposal;
import io.github.saint4723.mobilityops.engine.SeatBook.Ask;
import io.github.saint4723.mobilityops.engine.SeatBook.Leg;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Reservation;
import io.github.saint4723.mobilityops.web.SeatController;
import io.github.saint4723.mobilityops.web.StoreController;

/** 노선 승객이 돌아오는 편에서 내릴 때에 맞춰, 정류장 옆 보관함에서 가게의 물품을 받는 것을 확인한다. */
class LinkedOrderTest extends PlatformTest {
    static final String LINE = "pbv-weekday-commute", OUT = LINE + "/20270302-0700", BACK = LINE + "/20270302-0900";
    @Autowired StoreController stores;
    @Autowired SeatController screens;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        Path f = repo.resolve("YAML/services/robot-naseong.yaml");
        Files.writeString(f, Files.readString(f).replace("from: \"10:00\"", "from: \"06:00\""));
        platform.reset(TUESDAY.withHour(6).withMinute(30));
        assertEquals(List.of(), platform.configErrors());
        platform.shops().forEach(s -> platform.advertise(s, null));
    }

    void advertise(String text) {
        assertEquals(200, stores.ad(platform.shops().stream().filter(s -> s.id().equals("snack")).findFirst().orElseThrow().token(), new StoreController.Ad(text)).getStatusCode().value());
    }

    /** 정류장 2에서 내리는 왕복 예약 */
    Reservation book() {
        return platform.bookSeat(new Ask(List.of(new Leg(OUT, 0, 2), new Leg(BACK, 0, 1)), null, null, false));
    }

    Mission find(String token) {
        return engine.missions().stream().filter(m -> m.delivery != null && m.delivery.token.equals(token)).findFirst().orElseThrow();
    }

    @Test
    void theParcelWaitsInTheLockerWhenThePassengerGetsOff() {
        Reservation v = book();
        assertEquals(List.of(), platform.proposals(v)); // 소개를 올린 가게가 없다
        advertise("김밥 도시락");
        Proposal p = platform.proposals(v).getFirst();
        assertEquals(1, p.ride());
        assertNull(p.offer().why());
        assertEquals("LK-EAST", p.offer().locker());
        assertEquals(v.rides.get(1).alightAt, p.offer().at());
        assertEquals("김밥 도시락", screens.view(v.token).getBody().ads().getFirst().text());
        Mission m = find(platform.orderHomeward(v, p.service(), p.store(), "김밥 도시락 하나"));
        assertTrue(v.notices.getLast().text().contains("정류장 2 옆 동쪽 무인보관함에서"), v.notices.getLast().text());
        platform.acceptOrder(m.id, 0, null);
        assertTrue(m.delivery.order.readyAt.isAfter(platform.now().plusSeconds(7200)), "내릴 때에 맞춰 늦게 만든다: " + m.delivery.order.readyAt);
        until("08:00");
        assertNull(m.tasks.getFirst().agentId);
        for (int i = 0; i < 4 * 3600 && !m.delivery.to.full; i++) platform.advance(1);
        assertTrue(platform.now().isBefore(p.offer().at()), platform.now() + " " + p.offer().at());
        assertTrue(platform.now().isAfter(p.offer().at().minusSeconds(20 * 60)), platform.now() + " " + p.offer().at());
    }

    @Test
    void noOfferWhenItCannotBeReadyOrThereIsNoLocker() {
        advertise("김밥 도시락");
        Reservation far = platform.bookSeat(new Ask(List.of(new Leg(BACK, 0, 3)), null, null, false));
        assertTrue(platform.proposals(far).getFirst().offer().why().contains("무인보관함이 없습니다"));
        Reservation soon = platform.bookSeat(new Ask(List.of(new Leg(LINE + "/20270302-0645", 0, 1)), null, null, false));
        String why = platform.proposals(soon).getFirst().offer().why();
        assertTrue(why.contains("준비할 수 없습니다"), why);
        assertEquals(why, assertThrows(IllegalArgumentException.class, () -> platform.orderHomeward(soon, "robot-naseong", "snack", "김밥")).getMessage());
        until("10:10");
        assertEquals(List.of(), platform.proposals(soon)); // 이미 내렸다
    }

    @Test
    void cancellingTheRideTellsAboutTheOrder() {
        advertise("김밥 도시락");
        Reservation v = book();
        String token = platform.orderHomeward(v, "robot-naseong", "snack", "김밥");
        platform.cancelSeat(v, 1);
        assertTrue(v.notices.stream().anyMatch(n -> n.text().contains("맞춘 주문은 그대로 갑니다")), v.notices.toString());
        assertFalse(find(token).state.isFinal());
        assertEquals(List.of(token), screens.view(v.token).getBody().rides().get(1).orders());
    }

    @Test
    void displaysShowTimesAndAds() {
        advertise("김밥 도시락");
        var stop = screens.display(LINE, "S02", null).getBody();
        assertEquals("정류장 2", stop.title());
        assertEquals("정류장 3 방면", stop.rows().getFirst().name());
        assertEquals("김밥 도시락", stop.ads().getFirst().text());
        assertEquals(404, screens.display(LINE, "nowhere", null).getStatusCode().value());
        until("07:03");
        String bus = engine.run(OUT).trip().agentId;
        var inside = screens.display(null, null, bus).getBody();
        assertTrue(inside.title().endsWith("다음은 정류장 2"), inside.title());
        assertEquals("정류장 2", inside.rows().getFirst().name());
    }
}
