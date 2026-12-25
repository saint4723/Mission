package io.github.saint4723.mobilityops.mission;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** 차량 한 대에 생긴 장애나 이상 상황 한 건과, 관제 관리자와 현장요원이 처리한 과정. 끝날 때까지 이 차량 하나에 최대 권한이 주어진다. */
public class Incident {
    public int no;
    public String agentId;
    public String missionId; // 그때 하던 임무. 없으면 null
    public String type; // fault: 차량이 통보한 장애. 그 밖은 이상 상황의 종류
    public String what;
    public String code; // 장애의 오류 코드
    public String contact; // 인계 중에 생긴 이상 상황이면 그 접점의 이름
    public Instant at;
    public Instant closedAt;

    public Instant stopAskedAt; // 원격 정지를 요청한 때
    public String diagnosis; // 정지한 차량이 보낸 진단 정보
    public Instant restartAskedAt; // 원격 재기동을 요청하고 결과를 기다리는 중
    public Boolean restarted; // 마지막 재기동의 결과

    public String worker; // 출동한 현장요원
    public Instant dispatchAskedAt;
    public Instant dispatchedAt; // 차량이 현장 조작을 허용해 출동을 지시한 때
    public String workerToken; // 현장요원 화면의 열쇠
    public Instant workDoneAt;
    public String report; // 조치 결과
    public boolean excluded; // 고치지 못해 운용에서 뺌

    public boolean released; // 출발을 붙든 것을 관제 관리자가 풀었음
    public boolean proposed; // 보류가 길어져 어떻게 할지 정해 달라고 했음

    public boolean recovered; // 장애가 풀렸거나 이상 상황이 끝남
    public String collecting; // 현장요원이 화물을 꺼내야 하는 임무
    public String transferring; // 현장요원이 화물을 다른 로봇에 옮겨 실어야 하는 임무

    public boolean fault() {
        return "fault".equals(type);
    }

    /** 정류장에서 출발을 붙들고 있는 것. safetyHold: 차량이 스스로, orderHold: 관제가 지시 */
    public boolean hold() {
        return type != null && type.endsWith("Hold");
    }

    @JsonIgnore
    public boolean isClosed() {
        return closedAt != null;
    }
}
