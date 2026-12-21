package io.github.saint4723.mission.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.github.saint4723.mission.core.DocChecker;
import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.MissionRepo;

/** API를 부르지 않고 요청 본문과 초안 변환만 확인한다. */
class ScenarioGeneratorTest {

    @Test
    void requestBuildsWithStructuredSchema() throws Exception {
        MissionRepo repo = MissionRepo.open(Path.of(System.getProperty("mission.repo")));
        var req = new ScenarioGenerator.Request("세종시청에서 정부세종청사까지 왕복 노선", "2026-12-21", "demo-map",
                36.48, 127.289, repo.inputsOf(DocKind.PBV_TEMPLATE), repo.inputsOf(DocKind.ROBOT_TEMPLATE),
                List.of("route-demo-01 (시험 노선 01)"), null);
        var params = ScenarioGenerator.params(req);
        assertNotNull(params);
        assertTrue(Prompts.user(req).contains("tripCount"));
    }

    @Test
    void draftConvertsToValidDocuments() throws Exception {
        MissionRepo repo = MissionRepo.open(Path.of(System.getProperty("mission.repo")));
        DocChecker checker = new DocChecker(repo);
        GeoFrame frame = new GeoFrame("demo-map", 36.48, 127.289);

        var route = new ScenarioDraft.RouteDraft("route-sejong-01", "세종 시험 노선", "설명", "round-trip", "road-zone", 30,
                List.of(new ScenarioDraft.StopDraft("S01", "세종시청", 36.4800, 127.2890, Optional.of(60), List.of()),
                        new ScenarioDraft.StopDraft("S02", "정부세종청사", 36.5040, 127.2650, Optional.empty(),
                                List.of(new ScenarioDraft.Place("경유", 36.49, 127.28)))));
        var pbv = new ScenarioDraft.PbvDraft("PBV-SJ01-AM", "route-sejong-01", 10, 2, "2027-03-02T07:00:00+09:00", 20,
                new ScenarioDraft.Place("차고지", 36.478, 127.287), 8, 60, 5);
        var draft = new ScenarioDraft("pbv-route", "요약", Optional.of(route), Optional.of(pbv), Optional.empty(), List.of("가정"));
        List<DraftConverter.Generated> docs = DraftConverter.convert(draft, repo, frame);
        assertEquals(2, docs.size());
        assertEquals(DocKind.ROUTE, DocKind.of(docs.get(0).doc()));
        assertEquals(List.of(), checker.check(docs.get(0).doc()));
        // 새 노선은 아직 저장 전이라 routeRef 검사 전에 노선 목록에 없다: 노선 외의 오류가 없어야 한다
        var issues = checker.check(docs.get(1).doc());
        assertTrue(issues.stream().allMatch(i -> i.path().equals("params/route")), issues.toString());

        var robot = new ScenarioDraft.RobotDraft("ORD-2001", new ScenarioDraft.Place("상점", 36.481, 127.29),
                new ScenarioDraft.Place("아파트", 36.483, 127.293), new ScenarioDraft.Place("거점", 36.48, 127.289),
                3.5, "M", true, "chilled", "2027-03-02T14:00:00+09:00", "qr", 10, 30, "sidewalk-zone", 5);
        var d2 = new ScenarioDraft("robot-delivery", "요약", Optional.empty(), Optional.empty(), Optional.of(robot), List.of());
        var out = DraftConverter.convert(d2, repo, frame);
        assertEquals(1, out.size());
        assertEquals(DocKind.ROBOT_SPEC, DocKind.of(out.get(0).doc()));
        assertEquals(List.of(), checker.check(out.get(0).doc()));
        Map<String, Object> parcel = (Map<String, Object>) ((Map<String, Object>) out.get(0).doc().get("params")).get("parcel");
        assertEquals("chilled", parcel.get("temperature"));
    }
}
