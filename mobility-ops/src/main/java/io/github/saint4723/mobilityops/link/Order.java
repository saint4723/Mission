package io.github.saint4723.mobilityops.link;

import java.util.List;

/**
 * 차량 한 대에 보내는 주문. 같은 차량에 새 주문을 보내면 이전 주문을 대신한다.
 *
 * @param from 시작할 단계 번호. 이어서 하는 주문은 앞 단계를 건너뛴다
 */
public record Order(String orderId, String agentId, List<Step> steps, int from) {}
