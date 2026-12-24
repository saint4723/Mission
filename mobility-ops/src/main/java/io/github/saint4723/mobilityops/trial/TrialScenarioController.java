package io.github.saint4723.mobilityops.trial;

import org.springframework.context.annotation.Lazy;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import io.github.saint4723.mobilityops.editor.EditorLink;
import io.github.saint4723.mobilityops.web.ScenarioController;

/** 저장된 서비스와, 시험 운행에 쓴 뒤로 바뀐 것 */
@Lazy
@RestController
@RequestMapping("/api/trial")
class TrialScenarioController extends ScenarioController {
    TrialScenarioController(TrialWorld world, ConfigLoader loader, EditorLink editor) {
        super(world.get(PlatformService.class), loader, editor);
    }
}
