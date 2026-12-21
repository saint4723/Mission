package io.github.saint4723.mission.editor;

import java.util.List;
import java.util.Map;

import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mission.core.MissionRepo;

/** 편집 화면이 앱에 묻는 것. */
interface EditorContext {
    Settings settings();

    MissionRepo repo();

    /** 지도 id의 좌표 기준. 원점을 모르면 문서 안의 위경도가 적힌 위치로 구해 설정에 기억한다. */
    GeoFrame frameFor(String mapId, Map<String, Object> docRoot);

    /** 노선 id로 노선 찾기: 열린 탭(저장 전 포함)을 먼저, 없으면 저장소. */
    Map<String, Object> route(String id);

    /** 고를 수 있는 노선 id (저장소 + 열린 탭). */
    List<String> routeIds();

    void docChanged(DocPanel panel);
}
