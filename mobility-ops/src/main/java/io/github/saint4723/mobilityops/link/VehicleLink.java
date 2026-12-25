package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/** 차량 연동. 시뮬레이터, 실제 PBV·로봇 연동이 이 인터페이스를 구현한다. 상태는 StateListener로 보고한다. */
public interface VehicleLink {
    /**
     * OPEN과 CLOSE는 지금 하는 단계의 접점에서 적재함이나 문을 여닫으라는 것이다. 차량은 이 명령 없이 접점의 문을 여닫지 않는다.
     * TRANSFER는 무인보관함의 칸과 물품을 주고받는 일을 로봇이 스스로 여닫으며 끝내라는 것이다.
     * DEPART는 정류장에서 문을 닫고 기다리는 차량(WAIT_DEPART)에 떠나라는 것이다. 차량은 이 명령 없이 정류장을 떠나지 않는다.
     * TO_ROUTE와 TO_DEMAND는 운용 형태를 고정노선이나 수요응답형으로 바꾸라는 것이다.
     * STOP은 안전하게 멈추고 진단 정보를 보내라는 것, RESTART는 소프트웨어를 다시 켜라는 것, ALLOW_MANUAL과 END_MANUAL은 현장 조작을 허용하고 거두라는 것이다.
     */
    enum Command { HOLD, RESUME, CANCEL_ORDER, DEPART, OPEN, CLOSE, TRANSFER, STOP, RESTART, ALLOW_MANUAL, END_MANUAL, TO_ROUTE, TO_DEMAND }

    void send(Order order);

    void command(String agentId, Command command);

    /** 지금 접점에서 사람을 이때까지 기다리라고 알린다. 그만 기다릴지는 플랫폼이 정하고, 그때 새 주문을 보내거나 주문을 거둔다. */
    void waitUntil(String agentId, Instant until);

    /**
     * 정류장에 서서 열린 적재함에 현장요원이 싣거나 꺼낼 물품. 적재함은 정차할 때 함께 열리므로 개폐 명령도 코드도 없다.
     *
     * @param id   이 일의 이름. 임무 id/접점 이름
     * @param tag  물품 태그
     * @param bay  구획
     * @param load 싣는 것이면 true, 꺼내는 것이면 false
     */
    record Cargo(String id, String agentId, String tag, int bay, boolean load) {}

    /** 도착 알림. 현장요원에게 싣거나 꺼낼 물품을 알리고, 차량에는 감지할 구획을 알린다. */
    void cargo(Cargo c);

    /** 이 물품에 관해 현장요원이 알린 것과 차량이 감지한 것. 모르는 일이면 null */
    VehicleState.Contact cargoReport(String id);

    void forgetCargo(String id);

    interface StateListener {
        void onState(VehicleState state);
    }
}
