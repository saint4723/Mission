package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.saint4723.mobilityops.link.InfraLink.InfraCommand;
import io.github.saint4723.mobilityops.link.SimulatorLink;
import io.github.saint4723.mobilityops.mission.InfraFault;
import io.github.saint4723.mobilityops.store.PlatformStore;
import io.github.saint4723.mobilityops.web.FieldController;
import io.github.saint4723.mobilityops.web.FieldController.Report;

/** 이동형 인프라의 장애를 원격 재기동과 현장 출동으로 푸는 것을 확인한다. */
class InfraFaultTest extends PlatformTest {
    @Autowired SimulatorLink sim;
    @Autowired PlatformStore store;
    @Autowired FieldController field;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        Path f = repo.resolve("YAML/infra/test.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, """
                apiVersion: mission.platform/v1alpha1
                kind: InfraSet
                metadata: { id: infra-test, version: "0.1.0", title: 이동형 인프라 }
                units:
                  - { id: IF01, name: 북쪽 교차로, location: { mapId: demo-map, x: 100, y: 200 } }
                  - { id: IF02, name: 남쪽 교차로, location: { mapId: demo-map, x: 100, y: -200 } }
                """);
        platform.reset(TUESDAY);
        assertEquals(List.of(), platform.configErrors());
    }

    @AfterEach
    void remove() throws Exception {
        Files.delete(repo.resolve("YAML/infra/test.yaml"));
    }

    InfraFault only() {
        assertEquals(1, platform.infraFaults().size());
        return platform.infraFaults().getFirst();
    }

    @Test
    void aSoftwareFaultIsClearedByRestart() {
        platform.infraFault("IF01", SimulatorLink.SOFTWARE);
        InfraFault f = only();
        assertTrue(f.authority);
        assertNotNull(f.log);
        assertTrue(engine.incidents().open().isEmpty(), "차량의 일과는 따로다");
        platform.interveneInfra(f.no, "restart", null);
        assertThrows(IllegalArgumentException.class, () -> platform.interveneInfra(f.no, "dispatch", "김현장"));
        platform.advance(40);
        assertTrue(f.restarted);
        assertFalse(f.authority);
        assertEquals(List.of(), platform.infraFaults());
        assertTrue(happened("infraClosed"));
    }

    @Test
    void aHardwareFaultNeedsAWorkerAndPermission() {
        platform.infraFault("IF01", SimulatorLink.HARDWARE);
        InfraFault f = only();
        platform.interveneInfra(f.no, "restart", null);
        platform.advance(40);
        assertFalse(f.restarted);
        assertThrows(IllegalArgumentException.class, () -> platform.interveneInfra(f.no, "done", null));
        platform.interveneInfra(f.no, "dispatch", "김현장");
        assertNull(f.workerToken, "장치가 현장 조작을 허용한 뒤에 출동을 지시한다");
        platform.advance(1);
        assertNotNull(f.dispatchedAt);
        String token = f.workerToken;
        var seen = field.field(token).getBody();
        assertEquals("북쪽 교차로", seen.agentId());
        assertTrue(seen.infra());
        assertEquals(200, field.act(token, "done", new Report("감지기 교체")).getStatusCode().value());
        assertFalse(sim.infra("IF01").manual());
        assertFalse(f.authority);
        platform.advance(1);
        assertEquals(List.of(), platform.infraFaults());
        assertEquals("감지기 교체", f.report);
        assertEquals(404, field.field(token).getStatusCode().value());
    }

    @Test
    void theOrderWaitsUntilTheUnitAllowsManualWork() {
        platform.infraFault("IF01", SimulatorLink.HARDWARE);
        InfraFault f = only();
        platform.interveneInfra(f.no, "dispatch", "김현장");
        sim.command("IF01", InfraCommand.END_MANUAL); // 허용했다는 답이 없는 것과 같다
        platform.advance(40);
        assertNull(f.dispatchedAt);
        assertTrue(happened("infraUnanswered"));
        sim.command("IF01", InfraCommand.ALLOW_MANUAL);
        platform.advance(1);
        assertNotNull(f.dispatchedAt);
    }

    @Test
    void aUnitThatCouldNotBeFixedStaysOpenAndCanBeVisitedAgain() {
        platform.infraFault("IF01", SimulatorLink.HARDWARE);
        InfraFault f = only();
        platform.interveneInfra(f.no, "dispatch", "김현장");
        platform.advance(1);
        platform.interveneInfra(f.no, "exclude", "부품 없음");
        platform.advance(60);
        assertSame(f, only());
        assertFalse(f.authority);
        platform.interveneInfra(f.no, "dispatch", "박현장");
        assertTrue(f.authority);
        platform.advance(1);
        platform.interveneInfra(f.no, "done", null);
        platform.advance(1);
        assertEquals(List.of(), platform.infraFaults());
    }

    @Test
    void unitsAreHandledSeparatelyAndSurviveARestart() {
        platform.infraFault("IF01", SimulatorLink.HARDWARE);
        platform.infraFault("IF02", SimulatorLink.SOFTWARE);
        assertEquals(2, platform.infraFaults().size());
        platform.interveneInfra(platform.infraFaults().getLast().no, "restart", null);
        platform.advance(40);
        assertEquals("IF01", only().infraId);
        assertEquals(List.of("IF01"), store.infraFaults(platform.run()).stream().map(x -> x.infraId).toList());
        assertEquals(2, store.lastInfraFault(platform.run()));
    }
}
