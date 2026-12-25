package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;

/** 끝나지 않은 요청이 상한에 닿으면 새로 받지 않는 것 */
@TestPropertySource(properties = "mobility.request.max-open=2")
class RequestLimitTest extends PlatformTest {
    @BeforeEach
    void fresh() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
    }

    String book(int hour) {
        return platform.call(new CallPlanner.Request("drt-sejong-north", new Point(1500, 900), new Point(400, 700), 1, TUESDAY.withHour(hour), false));
    }

    long alerts() {
        return events.openAlerts().stream().filter(e -> e.type().equals("requestsFull")).count();
    }

    @Test
    void refusesWhenFullAndAcceptsAgainWhenOneEnds() {
        String first = book(15);
        book(16);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> book(17)).getMessage().contains("요청이 많아"));
        assertThrows(IllegalArgumentException.class, () -> platform.randomOrder("robot-naseong"));
        assertEquals(1, alerts(), "거절할 때마다 알리지 않는다");
        platform.cancel(first);
        book(17);
    }
}
