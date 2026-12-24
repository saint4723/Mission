package io.github.saint4723.mobilityops.mission;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Step;

/** 임무 한 건. 만들 때의 설정을 모두 담고 있어, 나중에 설정이 바뀌어도 끝까지 그대로 수행한다. DB에 JSON으로 저장한다. */
public class Mission {
    /** 임무 7상태 (spec/schema/common.schema.json) */
    public enum State {
        CREATED, PLANNED, RUNNING, SUSPENDED, REPLANNING, COMPLETED, FAILED, CANCELLED;

        public boolean isFinal() {
            return this == COMPLETED || this == FAILED || this == CANCELLED;
        }
    }

    /** 태스크 5상태 */
    public enum TaskState {
        WAITING, ASSIGNED, RUNNING, COMPLETED, FAILED;

        public boolean isFinal() {
            return this == COMPLETED || this == FAILED;
        }
    }

    public enum TripState { PLANNED, RUNNING, COMPLETED, INTERRUPTED, CANCELLED }

    public static class Trip {
        public int index;
        public int slot; // 차량 자리 (템플릿의 replicas)
        public Instant departure;
        public Instant actualDeparture;
        public TripState state = TripState.PLANNED;
        public String agentId;
        public boolean riskNotified;
        public boolean released; // 서비스를 중지해 내려놓은 회차. 다시 시작하면 새 임무가 맡는다
    }

    /** 요청의 결과. DELIVERED는 화물을 전달했거나 승객이 내린 것, NO_SHOW는 승객이 나타나지 않은 것 */
    public enum Result { DELIVERED, RETURNED, FAILED, NO_SHOW }

    /** 요청 한 건으로 만든 임무(배송, 호출)에 공통인 것 */
    public abstract static class Request {
        public int no;
        public Instant requestedAt; // 요청을 받은 때. 이 값을 적기 전에 받은 요청은 null
        public String pickupName;
        public double pickupX, pickupY, destX, destY;
        public Instant deadline; // 배송은 전달 기한, 호출은 탑승 예정 시각
        public Result result; // 끝나기 전에는 null
        public Instant finishedAt;
        public boolean riskNotified;
        public boolean soonNotified; // 곧 도착한다고 알렸음
        public String token = newToken(); // 고객 화면의 열쇠. 아는 사람만 이 요청을 볼 수 있다
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private static String newToken() {
        byte[] b = new byte[18];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().encodeToString(b);
    }

    /** 호출형 운행. 한 팀만 태운다 */
    public static class Call extends Request {
        public int passengers;
        public Instant reservedAt; // 바로 부른 호출이면 null
        public String plannedAgent; // 탑승 시각을 약속할 때 가기로 정한 차량. 예약이면 null
        public Instant latestPickup; // 이때까지 차량을 정하지 못하면 포기한다
        public int pickupMovedM, dropoffMovedM; // 정차 금지 구역이라 옮긴 거리
        public boolean onboard;
        public boolean stranded; // 고장 난 차량 안에서 대체 차량을 기다림
        public String strandedIn; // 그 고장 난 차량
        public Instant boardedAt;
        public Instant arrivedAt; // 탑승지에 도착한 때
        public int boardingWaitMin; // 승객이 나타나지 않을 때 기다리는 시간
        public boolean simNoPassenger; // 시뮬레이션: 승객이 나타나지 않음
    }

    /** 배송로봇 임무의 화물과 진행 (노선 임무에는 없음) */
    public static class Delivery extends Request {
        public double weightKg;
        public String size;
        public String temperature;
        public String handoverMethod;
        public boolean loaded; // 화물이 로봇에 실려 있음
        public boolean noShow; // 수령인이 없어 픽업지로 되돌리는 중이거나 되돌렸음
        public boolean simNoRecipient; // 시뮬레이션: 수령인이 나타나지 않음
        public boolean returnToBase; // 수령인이 없으면 픽업지가 아니라 로봇 거점으로 가져간다
    }

    /** 연계 배송에서 화물이 거쳐 가는 길과 지금 있는 곳. delivery와 함께 있다 */
    public static class Relay {
        public String method; // 환적 방식 (common.schema.json의 transferMethod)
        public List<HubStop> hubs = new ArrayList<>(); // 지나는 순서대로
        public String locker;
        public String holder; // 화물을 싣고 있는 차량
        public String heldAt; // 차량에 없을 때 화물이 있는 곳의 이름. 아직 싣지 않았으면 null
        public String ridingIn; // 화물을 실은 로봇이 타고 있는 PBV
        public Instant detourAt; // 막힌 거점을 피할 길을 다음에 찾아볼 때. 막히지 않았으면 null
    }

    public record HubStop(String id, String name, double x, double y) {}

    public static class Task {
        public String id;
        public String templateTask;
        public String title;
        public int slot; // 같은 차량이 하는 태스크끼리 같다
        public TaskState state = TaskState.WAITING;
        public List<String> after = new ArrayList<>();
        public String sameAgentAs;
        public List<String> requires = new ArrayList<>();
        public String zone;
        public Integer minBatteryPct;
        public Integer minPassengerCapacity;
        public Double maxWeightKg; // 실을 화물의 무게
        public String parcelSize;
        public List<Step> steps = new ArrayList<>();
        public int progress; // 다음에 끝낼 단계
        public String agentId;
        public String orderId;
        public int orderSeq;
        public Instant startedAt;
        public Instant endedAt;
        public boolean waitingReported;
        public List<String> syncWith = new ArrayList<>(); // 함께 시작해야 하는 다른 차량의 태스크
        public Integer waitMin; // 상대를 기다리는 최대 시간
        public String arriveWith; // 이 태스크가 끝날 때에 맞춰 도착하도록 늦춰 떠난다
        public List<String> staffHours = new ArrayList<>(); // 현장요원이 있어야 하는 태스크의 근무 시간
        public String hub; // 이 태스크를 하는 중계거점. 그곳으로 가는 길도 포함한다
        public String bay; // PBV가 이 태스크 동안 자리를 차지하는 중계거점. 그곳으로 가는 길도 포함한다
        public Instant readySince; // 상대를 기다리기 시작한 때
    }

    /** 예외 규칙을 실행하는 중인 기록. 재할당을 기다리는 동안 서버가 꺼져도 이어 갈 수 있게 저장한다. */
    public static class RuleRun {
        public String event;
        public String taskId;
        public String agentId;
        public int next;
        public boolean previousFailed;
        public Instant reassignUntil;
    }

    public String id;
    public int run;
    public String serviceId;
    public String title;
    public String template;
    public String routeId;
    public State state = State.CREATED;
    public boolean held; // 운영자가 보류함
    public boolean cancelling; // 운영자가 취소하는 중이거나 취소했음
    public boolean withdrawn; // 시작하기 전에 설정이 바뀌어 새 임무로 대신함. 화면에는 보이지 않는다
    public boolean released; // 서비스를 중지해 떠난 회차까지만 운행함
    public String warning; // 계획 단계에서 발견한 문제 (차량 부족 등)
    public Instant startAt; // 첫 회차 출발
    public int toleranceSec;
    public List<String> allowedAgents = new ArrayList<>();
    public Agent.Odd serviceOdd;
    public Delivery delivery; // 배송 임무가 아니면 null
    public Relay relay; // 연계 배송이 아니면 null
    public Call call; // 호출 임무가 아니면 null
    public List<Trip> trips = new ArrayList<>();
    public List<Task> tasks = new ArrayList<>();
    public Map<String, List<Map<String, Object>>> exceptions = Map.of();
    public List<RuleRun> rules = new ArrayList<>();

    /** 배송이나 호출이면 그 요청, 노선 임무이면 null */
    public Request request() {
        return delivery != null ? delivery : call;
    }

    public Task task(String taskId) {
        return tasks.stream().filter(t -> t.id.equals(taskId)).findFirst().orElse(null);
    }

    public Trip trip(int index) {
        return trips.stream().filter(t -> t.index == index).findFirst().orElse(null);
    }

    public List<Task> slot(int slot) {
        return tasks.stream().filter(t -> t.slot == slot).toList();
    }
}
