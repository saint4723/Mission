package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.convention.TestBean;

import io.github.saint4723.mobilityops.PlatformService.Connection;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.web.ApiController;
import io.github.saint4723.mobilityops.web.ApiController.ServiceState;
import io.github.saint4723.mobilityops.web.ApiController.ServiceView;
import io.github.saint4723.mobilityops.web.RequestController;

/** 기본 설정의 실제 운영: 실차를 연결하기 전에는 차량이 하나도 없는 것과 같다 */
class NoLinkTest extends PlatformTest {
    @TestBean TimeMode timeMode;
    @Autowired ApiController api;
    @Autowired RequestController requests;

    static TimeMode timeMode() {
        return new TimeMode(true, () -> PlatformService.kst(TUESDAY.withHour(13)));
    }

    @Test
    void withoutConnectedVehiclesNoRequestIsAccepted() {
        assertTrue(fleet.agents().stream().allMatch(a -> platform.connection(a.id()) == Connection.DISCONNECTED));
        platform.config().services().keySet().forEach(platform::startService);
        platform.advance(120);
        for (Object o : (List<?>) api.snapshot(0).get("services")) {
            ServiceView s = (ServiceView) o;
            assertEquals(s.id().equals("pbv-weekday-commute") ? ServiceState.CLOSED : ServiceState.NO_LINK, s.state(), s.id());
        }
        var q = new DeliveryPlanner.Request("robot-naseong", null, null, null, 1.0, "S", "ambient", "pin", 60, false);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> platform.order(q)).getMessage().contains("연결된 차량이 없어"));
        assertTrue(requests.info().calls().services().stream().allMatch(s -> s.closed() != null));
    }
}
