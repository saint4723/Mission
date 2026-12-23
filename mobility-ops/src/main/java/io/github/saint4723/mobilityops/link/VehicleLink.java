package io.github.saint4723.mobilityops.link;

/** 차량 연동. 시뮬레이터, 실제 PBV·로봇 연동이 이 인터페이스를 구현한다. 상태는 StateListener로 보고한다. */
public interface VehicleLink {
    enum Command { HOLD, RESUME, CANCEL_ORDER }

    void send(Order order);

    void command(String agentId, Command command);

    interface StateListener {
        void onState(VehicleState state);
    }
}
