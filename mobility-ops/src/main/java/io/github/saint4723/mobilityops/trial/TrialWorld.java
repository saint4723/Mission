package io.github.saint4723.mobilityops.trial;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.engine.InfraDesk;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.engine.SeatBook;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.link.Travel;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.store.PlatformStore;
import jakarta.annotation.PreDestroy;

/**
 * 시뮬레이션 화면이 쓰는 또 하나의 운행. 상태를 지니는 모듈을 모두 따로 만들고 DB도 trial 스키마에 나누어 두므로,
 * 여기서 무엇을 해도 서비스 관제의 운행은 바뀌지 않는다. 저장된 설정 파일과 할당 알고리즘은 함께 쓴다.
 * 시뮬레이션 화면을 처음 열 때 만든다.
 */
@Lazy
@Component
public class TrialWorld {
    static final String SCHEMA = "trial";

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

    public TrialWorld(ApplicationContext main, DataSource db) {
        Flyway.configure().dataSource(db).schemas(SCHEMA).load().migrate();
        context.setParent(main); // 여기에 없는 것은 관제의 것을 쓴다
        context.register(TrialDatabase.class, PlatformService.class, MissionEngine.class, SeatBook.class, InfraDesk.class, FleetRegistry.class, SimulatorLink.class, Travel.class, EventLog.class, PlatformStore.class,
                RouteMissionPlanner.class, DeliveryPlanner.class, CallPlanner.class, RelayPlanner.class);
        context.refresh();
        get(PlatformService.class).clock(null, true); // 보는 사람이 없는데 돌지 않게, 돌려 달라고 할 때까지 멈춰 둔다
    }

    public <T> T get(Class<T> type) {
        return context.getBean(type);
    }

    @PreDestroy
    void close() {
        context.close();
    }
}
