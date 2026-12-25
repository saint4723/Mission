package io.github.saint4723.mobilityops.mission;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** 노선 좌석 예약 한 건. 운행편 하나의 좌석 하나가 단위이고, 왕복이나 정기 예약은 여러 운행편을 담는다. 예약이 있어도 임무는 생기지 않고, 차량에는 예약을 보내지 않는다. */
public class Reservation {
    /**
     * WAITING: 만석이라 자리가 나기를 기다림. CONFIRMED: 좌석을 받음. BOARDED: 승차 기록이 있음. DONE: 내림.
     * NO_SHOW: 타지 않은 채 차량이 떠남. CANCELLED: 승객이 취소했거나 기한 안에 고치지 않음. ENDED: 운행편이 결행되었거나 끝내 자리가 나지 않음
     */
    public enum RideState {
        WAITING, CONFIRMED, BOARDED, DONE, NO_SHOW, CANCELLED, ENDED;

        /** 앞으로 탈 수 있는지 */
        public boolean ahead() {
            return this == WAITING || this == CONFIRMED;
        }
    }

    /** 운행편 하나의 좌석. from과 to는 운행편 안에서 타고 내리는 정류장의 순서 */
    public static class Ride {
        public String trip; // 운행편 식별자
        public String serviceId;
        public int from, to;
        public String fromStop, toStop, fromName, toName;
        public Instant boardAt; // 시각표에서 타는 정류장을 떠나는 때
        public Instant alightAt;
        public RideState state;
        public String why; // 끝난 까닭
        public String agentId;
        public Instant boardedAt; // 승차 기록
        public Instant alightedAt; // 하차 기록. 하차 인증은 하지 않아도 된다
        public Instant endedAt;
        public Instant changeBy; // 시각표가 바뀌어 이때까지 고쳐야 함. 아니면 null
        public String change; // 무엇이 바뀌었는지
        public boolean canKeep; // 바뀐 대로 그냥 탈 수 있는지
        public boolean soon, hurry, arrived, unmanned, nearing; // 알림을 이미 보냈는지
        public List<String> orders = new ArrayList<>(); // 내릴 때에 맞춰 낸 주문의 고객 화면 열쇠
        public int lateTold; // 마지막으로 알린 지연(분)
    }

    public record Notice(Instant at, String text) {}

    public int no;
    public String token = Mission.newToken(); // 고객 화면의 열쇠
    public String code; // 승차 인증 번호
    public String title;
    public boolean regular; // 정기 예약
    public boolean round; // 왕복 예약
    public Instant askedAt;
    public boolean simAbsent; // 시뮬레이션: 승객이 나타나지 않음
    public List<Ride> rides = new ArrayList<>();
    public List<Notice> notices = new ArrayList<>();

    @JsonIgnore
    public boolean isOver() {
        return rides.stream().noneMatch(r -> r.state.ahead() || r.state == RideState.BOARDED);
    }

    public Instant lastAt() {
        return rides.stream().map(r -> r.alightAt).max(Instant::compareTo).orElse(askedAt);
    }
}
