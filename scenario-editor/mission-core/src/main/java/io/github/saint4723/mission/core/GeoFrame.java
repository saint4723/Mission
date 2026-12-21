package io.github.saint4723.mission.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 지도 좌표(mapId, x, y; 미터)와 위경도 사이 변환. 지도마다 원점(x=0, y=0)의 위경도를 정하고
 * x는 동쪽, y는 북쪽으로 늘어나는 국지 평면으로 본다(수 km 범위에서 오차 수 cm 수준).
 */
public record GeoFrame(String mapId, double originLat, double originLon) {
    private static final double R = 6_378_137.0;

    public record LatLon(double lat, double lon) {}

    public double[] toXY(double lat, double lon) {
        double x = Math.toRadians(lon - originLon) * R * Math.cos(Math.toRadians(originLat));
        double y = Math.toRadians(lat - originLat) * R;
        return new double[] {x, y};
    }

    public LatLon toLatLon(double x, double y) {
        double lat = originLat + Math.toDegrees(y / R);
        double lon = originLon + Math.toDegrees(x / (R * Math.cos(Math.toRadians(originLat))));
        return new LatLon(lat, lon);
    }

    /** 위치 값(location 맵)의 위경도. lat/lon이 적혀 있으면 그것을, 없으면 x, y로 계산한다. */
    public LatLon latLonOf(Map<String, Object> loc) {
        Double lat = Docs.num(loc.get("lat"));
        Double lon = Docs.num(loc.get("lon"));
        if (lat != null && lon != null) return new LatLon(lat, lon);
        Double x = Docs.num(loc.get("x"));
        Double y = Docs.num(loc.get("y"));
        return toLatLon(x == null ? 0 : x, y == null ? 0 : y);
    }

    /** 위경도로 위치 값을 만든다. x, y는 0.1 m, 위경도는 소수 7자리(약 1 cm)로 반올림한다. */
    public Map<String, Object> location(double lat, double lon, boolean withLatLon) {
        double[] xy = toXY(lat, lon);
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("mapId", mapId);
        loc.put("x", round(xy[0], 1));
        loc.put("y", round(xy[1], 1));
        if (withLatLon) {
            loc.put("lat", round(lat, 7));
            loc.put("lon", round(lon, 7));
        }
        return loc;
    }

    /** 위치 값을 새 위경도로 옮긴다. theta 같은 다른 값은 그대로 둔다. */
    public void move(Map<String, Object> loc, double lat, double lon, boolean withLatLon) {
        Map<String, Object> n = location(lat, lon, withLatLon || loc.containsKey("lat"));
        loc.put("mapId", mapId);
        loc.put("x", n.get("x"));
        loc.put("y", n.get("y"));
        if (n.containsKey("lat")) {
            loc.put("lat", n.get("lat"));
            loc.put("lon", n.get("lon"));
        }
    }

    /** 원점을 모르는 지도에서 위경도가 함께 적힌 위치 하나로 원점을 거꾸로 구한다. */
    public static GeoFrame fromSample(String mapId, double x, double y, double lat, double lon) {
        double originLat = lat - Math.toDegrees(y / R);
        double originLon = lon - Math.toDegrees(x / (R * Math.cos(Math.toRadians(originLat))));
        return new GeoFrame(mapId, originLat, originLon);
    }

    static Object round(double v, int digits) {
        double f = Math.pow(10, digits);
        double r = Math.round(v * f) / f;
        if (r == Math.rint(r) && Math.abs(r) < 1e9) return (int) r;
        return r;
    }
}
