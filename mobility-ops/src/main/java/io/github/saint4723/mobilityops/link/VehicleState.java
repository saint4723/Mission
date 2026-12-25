package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/**
 * 차량이 보고하는 상태 (플랫폼 공통 메시지).
 *
 * @param orderId   수행 중이거나 마지막으로 끝낸 주문
 * @param stepIndex 다음에 끝낼 단계 번호. 단계 수와 같으면 주문을 마친 것이다
 * @param ridingIn  이 로봇이 타고 있는 PBV. 타지 않았으면 null
 * @param maintenance 장애와 원격 조치의 상태
 * @param passengers 지금 타고 있는 승객 수. 셀 장치가 없으면 null
 * @param hold      안전 문제로 차량이 스스로 출발하지 않는 까닭. 아니면 null
 * @param form      지금의 운용 형태. 형태를 바꾸지 않는 차량이면 null
 * @param contact   사람을 확인하는 단계를 하는 중이면 그 진행. 아니면 null
 */
public record VehicleState(String agentId, double x, double y, double speedKph, double batteryPct, Mode mode, boolean faulted,
                           String orderId, int stepIndex, Instant at, String ridingIn, Contact contact, Maintenance maintenance, Integer passengers, String hold, Form form) {
    /** 접점을 쓰지 않는 상태 */
    public VehicleState(String agentId, double x, double y, double speedKph, double batteryPct, Mode mode, boolean faulted, String orderId, int stepIndex, Instant at, String ridingIn) {
        this(agentId, x, y, speedKph, batteryPct, mode, faulted, orderId, stepIndex, at, ridingIn, null, null);
    }

    /** 탑승 인원을 세지 않는 상태 */
    public VehicleState(String agentId, double x, double y, double speedKph, double batteryPct, Mode mode, boolean faulted, String orderId, int stepIndex, Instant at, String ridingIn, Contact contact, Maintenance maintenance) {
        this(agentId, x, y, speedKph, batteryPct, mode, faulted, orderId, stepIndex, at, ridingIn, contact, maintenance, null, null, null);
    }

    /**
     * 장애와 관제의 원격 조치에 대한 답. 아무 일도 없으면 null
     *
     * @param code      장애의 오류 코드
     * @param diagnosis 원격 정지(STOP)한 뒤의 내부 진단 정보
     * @param restarted 원격 재기동(RESTART)이 끝났으면 성공했는지, 하지 않았거나 하는 중이면 null
     * @param manual    현장요원이 현장 조작부로 다룰 수 있는 상태인지
     * @param unlocked  명령 없이 문이나 적재함의 잠금이 풀렸는지
     */
    public record Maintenance(String code, String diagnosis, Boolean restarted, boolean manual, boolean unlocked) {}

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

    /** 운용 형태. ROUTE: 고정노선, DEMAND: 수요응답형 */
    public enum Form { ROUTE, DEMAND }

    public enum Mode { IDLE, MOVING, AT_STOP, HELD, FAULT }
}
