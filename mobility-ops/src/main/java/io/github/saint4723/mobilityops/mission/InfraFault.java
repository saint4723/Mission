package io.github.saint4723.mobilityops.mission;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** 이동형 인프라 한 대에 생긴 장애 한 건과, 관제 관리자와 현장요원이 처리한 과정. */
public class InfraFault {
    public int no;
    public String infraId;
    public String name;
    public String code;
    public String log; // 진단 로그
    public Instant at;
    public Instant closedAt;
    public boolean authority; // 이 장치 하나에 최대 권한이 주어져 있는지

    public Instant restartAskedAt; // 원격 재기동을 요청하고 결과를 기다리는 중
    public Boolean restarted; // 마지막 재기동의 결과

    public String worker; // 출동한 현장요원
    public Instant dispatchAskedAt;
    public Instant dispatchedAt; // 장치가 현장 조작을 허용해 출동을 지시한 때
    public boolean unanswered; // 현장 조작을 허용했다는 답이 오지 않았다고 알렸음
    public String workerToken; // 현장요원 화면의 열쇠
    public Instant workDoneAt;
    public Boolean fixed; // 현장에서 고쳤다고 했는지
    public String report; // 조치 결과

    @JsonIgnore
    public boolean isClosed() {
        return closedAt != null;
    }

    /** 현장요원을 보냈고 아직 결과를 받지 못했는지 */
    @JsonIgnore
    public boolean isWorking() {
        return dispatchAskedAt != null && workDoneAt == null;
    }
}
