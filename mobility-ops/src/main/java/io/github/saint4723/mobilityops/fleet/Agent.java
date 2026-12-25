package io.github.saint4723.mobilityops.fleet;

import java.util.List;
import java.util.Set;

/** 등록된 차량·로봇 (fleet/ 파일). odd가 null이면 운행 조건을 적지 않은 것이다. */
public record Agent(String id, String type, String name, Set<String> capabilities, int passengerCapacity, String home, double homeX,
                    double homeY, Odd odd, Cargo cargo) {
    /** 시간대·날씨가 비어 있으면 제한 없음 */
    public record Odd(List<String> zones, List<String> timeOfDay, List<String> weather, Double maxSpeedKph) {}

    /** 적재 능력. 화물을 싣지 않는 차량은 null. compartments: 따로 잠그고 여는 구획의 수 */
    public record Cargo(double maxWeightKg, List<String> sizes, List<String> temperatures, int compartments) {}

    public double maxSpeedKph() {
        return odd == null || odd.maxSpeedKph() == null ? 30 : odd.maxSpeedKph();
    }
}
