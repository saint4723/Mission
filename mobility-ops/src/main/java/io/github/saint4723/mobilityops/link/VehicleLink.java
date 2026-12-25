package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/** 차량 연동. 시뮬레이터, 실제 PBV·로봇 연동이 이 인터페이스를 구현한다. 상태는 StateListener로 보고한다. */
public interface VehicleLink {
    /** OPEN과 CLOSE는 지금 하는 단계의 접점에서 적재함이나 문을 여닫으라는 것이다. 차량은 이 명령 없이 접점의 문을 여닫지 않는다. */
    enum Command { HOLD, RESUME, CANCEL_ORDER, OPEN, CLOSE }

    void send(Order order);

    void command(String agentId, Command command);

    /** 지금 접점에서 사람을 이때까지 기다리라고 알린다. 그만 기다릴지는 플랫폼이 정하고, 그때 새 주문을 보내거나 주문을 거둔다. */
    void waitUntil(String agentId, Instant until);

    interface StateListener {
        void onState(VehicleState state);
    }
}
