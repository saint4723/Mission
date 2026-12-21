package io.github.saint4723.mission.editor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import io.github.saint4723.mission.core.GeoFrame;

/** 사용자 설정. ~/.mission-scenario-editor/settings.json 에 저장한다. */
public final class Settings {
    /** 세종시청 부근. 원점을 모르는 지도는 여기를 원점으로 본다. */
    public static final double[] DEFAULT_ORIGIN = {36.4801, 127.2890};
    public static final String OSM_TILES = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";

    public String lastRepo;
    /** Claude API 키. 비우면 ANTHROPIC_API_KEY 환경 변수나 `ant auth login` 로그인 정보를 쓴다. */
    public String apiKey = "";
    public String defaultMapId = "demo-map";
    /** mapId → 원점 [위도, 경도] */
    public Map<String, double[]> origins = new LinkedHashMap<>(Map.of("demo-map", DEFAULT_ORIGIN.clone()));
    public String tileUrl = OSM_TILES;
    public boolean showTiles = true;
    /** 지도에서 위치를 찍을 때 위경도(lat, lon)도 함께 쓸지 */
    public boolean writeLatLon = true;

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    public static Path dir() {
        return Path.of(System.getProperty("user.home"), ".mission-scenario-editor");
    }

    private static Path file() {
        return dir().resolve("settings.json");
    }

    public static Settings load() {
        try {
            if (Files.exists(file())) return JSON.readValue(file().toFile(), Settings.class);
        } catch (IOException e) {
            System.err.println("설정을 읽지 못해 기본값을 씁니다: " + e.getMessage());
        }
        return new Settings();
    }

    public void save() {
        try {
            Files.createDirectories(dir());
            JSON.writeValue(file().toFile(), this);
        } catch (IOException e) {
            System.err.println("설정을 저장하지 못했습니다: " + e.getMessage());
        }
    }

    public GeoFrame frame(String mapId) {
        String id = mapId == null || mapId.isBlank() ? defaultMapId : mapId;
        double[] o = origins.getOrDefault(id, DEFAULT_ORIGIN);
        return new GeoFrame(id, o[0], o[1]);
    }

    public boolean hasOrigin(String mapId) {
        return origins.containsKey(mapId);
    }
}
