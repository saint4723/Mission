package io.github.saint4723.mobilityops.link;

import java.time.Instant;

/** 이동형 인프라 연동. 시뮬레이터나 실제 장치 연동이 이 인터페이스를 구현한다. */
public interface InfraLink {
    /** RESTART: 하드웨어 재기동, ALLOW_MANUAL: 현장 조작 허용, END_MANUAL: 현장 조작 허용 해제 */
    enum InfraCommand { RESTART, ALLOW_MANUAL, END_MANUAL }

    /**
     * 장치가 알려 온 상태.
     *
     * @param code      장애의 오류 코드. 장애가 없으면 null
     * @param log       장애와 함께 온 진단 로그
     * @param restarted 마지막 재기동의 결과. 다시 켜는 중이거나 켠 적이 없으면 null
     * @param manual    현장 조작을 허용한 상태인지
     */
    record InfraState(Instant at, String code, String log, Boolean restarted, boolean manual) {}

    /** 연결된 적이 없는 장치면 null */
    InfraState infra(String id);

    void command(String id, InfraCommand c);
}
