package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/**
 * 차량이 보고하는 상태 (플랫폼 공통 메시지).
 *
 * @param orderId   수행 중이거나 마지막으로 끝낸 주문
 * @param stepIndex 다음에 끝낼 단계 번호. 단계 수와 같으면 주문을 마친 것이다
 * @param outcome   마지막으로 끝낸 단계가 정상 완료이면 null
 * @param ridingIn  이 로봇이 타고 있는 PBV. 타지 않았으면 null
 * @param contact   사람을 확인하는 단계를 하는 중이면 그 진행. 아니면 null
 */
public record VehicleState(String agentId, double x, double y, double speedKph, double batteryPct, Mode mode, boolean faulted,
                           String orderId, int stepIndex, Outcome outcome, Instant at, String ridingIn, Contact contact) {
    /** 접점을 쓰지 않는 상태 */
    public VehicleState(String agentId, double x, double y, double speedKph, double batteryPct, Mode mode, boolean faulted, String orderId, int stepIndex, Outcome outcome, Instant at, String ridingIn) {
        this(agentId, x, y, speedKph, batteryPct, mode, faulted, orderId, stepIndex, outcome, at, ridingIn, null);
    }

    /**
     * 지금 단계의 접점에서 벌어진 일. 단계가 끝나면 없어진다.
     *
     * @param key           접점의 이름 (Step.contact)
     * @param authenticated 검증 정보와 맞는 코드를 받았는지
     * @param wrong         틀린 코드를 받은 횟수
     * @param open          적재함이나 문이 열려 있는지
     * @param declaredBy    사람이 마쳤다고 알린 방법. 아직이면 null
     * @param observed      물품이나 승객이 실제로 옮겨진 것을 감지했는지. 감지할 장치가 없으면 null
     * @param closed        닫으라는 명령을 받고 완전히 닫혔는지
     */
    public record Contact(String key, boolean authenticated, int wrong, boolean open, String declaredBy, Boolean observed, boolean closed) {}

    /** 마지막으로 끝낸 단계의 결과 가운데 정상 완료가 아닌 것 */
    public enum Outcome { NO_RECIPIENT, NO_PASSENGER }

    public enum Mode { IDLE, MOVING, AT_STOP, HELD, FAULT }
}
