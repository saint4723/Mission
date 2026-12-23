package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/**
 * 차량이 보고하는 상태 (플랫폼 공통 메시지).
 *
 * @param orderId   수행 중이거나 마지막으로 끝낸 주문
 * @param stepIndex 다음에 끝낼 단계 번호. 단계 수와 같으면 주문을 마친 것이다
 */
public record VehicleState(String agentId, double x, double y, double speedKph, double batteryPct, Mode mode, boolean faulted,
                           String orderId, int stepIndex, Instant at) {
    public enum Mode { IDLE, MOVING, AT_STOP, HELD, FAULT }
}
