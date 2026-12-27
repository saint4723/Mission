package io.github.saint4723.mobilityops.assign;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.VehicleState;

/**
 * 차량 할당. 차량을 기다리는 일들과, 일마다 갈 수 있는 차량을 받아 누가 무엇을 할지 정한다.
 * 다른 알고리즘(ETRI)은 이 인터페이스를 구현하고 설정 mobility.allocator로 골라 바꿔 끼운다.
 * 능력, 정원, 배터리, ODD는 엔진이 이미 걸렀고, 결과도 엔진이 확인한 뒤에 따른다.
 */
public interface Allocator {
    /**
     * @param x        일을 시작할 곳 (픽업지, 탑승지, 첫 정류장, 중계거점)
     * @param due      늦어도 이때까지는 도착해야 하는 시각. 없으면 null
     * @param priority 지금의 우선순위 (1~9, 1이 가장 높음). 오래 기다려 올라간 것까지 셈한 값이다
     * @param current  이미 가고 있는 차량. 아직 정하지 않았으면 null
     */
    record Job(String missionId, String taskId, double x, double y, Instant due, int priority, String current, List<Option> options) {}

    /** seconds는 차량이 지금 있는 곳에서 길을 따라 시작할 곳까지 가는 시간 */
    record Option(Agent agent, VehicleState state, double seconds) {}

    /**
     * @param jobs 차량을 먼저 받을 순서. 기다리는 배송은 우선순위가 높은 것부터, 같으면 먼저 들어온 것부터다. current가 있는 일은 차량을 바꿀 수는 있어도 빼앗을 수는 없다
     * @return 임무 id마다 보낼 차량의 id. 보낼 차량이 없는 일은 넣지 않는다. 한 차량은 한 번만 쓴다
     */
    Map<String, String> assign(Instant now, List<Job> jobs);

    /** 이미 떠난 차량의 일도 다시 따져 볼지. false면 current가 있는 일은 주지 않는다 */
    default boolean revises() {
        return true;
    }
}
