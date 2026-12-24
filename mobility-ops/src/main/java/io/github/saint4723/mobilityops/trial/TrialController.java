package io.github.saint4723.mobilityops.trial;

import org.springframework.context.annotation.Lazy;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.notify.OperatorWebhook;
import io.github.saint4723.mobilityops.web.ApiController;

/** 시뮬레이션 화면이 부르는 API. 관제 화면의 /api와 같은 일을 시험 운행에 한다. */
@Lazy
@RestController
@RequestMapping("/api/trial")
class TrialController extends ApiController {
    TrialController(TrialWorld world, OperatorWebhook webhook) {
        super(world.get(PlatformService.class), world.get(MissionEngine.class), world.get(FleetRegistry.class), world.get(EventLog.class), world.get(Travel.class), webhook);
    }
}
