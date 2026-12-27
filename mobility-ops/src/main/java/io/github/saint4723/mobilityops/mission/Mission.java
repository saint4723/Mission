package io.github.saint4723.mobilityops.mission;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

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
        public String key; // 운행편 식별자: 서비스/운행일-첫 정류장 출발 시각. 이 값을 적기 전의 회차는 null
        public String name; // 임시편이거나 차량을 바꾼 회차의 이름. 보통이면 null
        public int capacity; // 판매 기준 정원
        public List<RouteMissionPlanner.Visit> visits = List.of(); // 이 운행편의 시각표
        public int slot; // 차량 자리 (템플릿의 replicas)
        public Instant departure;
        public Instant actualDeparture;
        public TripState state = TripState.PLANNED;
        public String agentId;
        public boolean riskNotified;
        public boolean released; // 서비스를 중지하거나 차량을 바꾸어 내려놓은 회차. 다른 임무가 맡는다

        public String label() {
            return name != null ? name : (index + 1) + "회차";
        }
    }

    /** 운행 중에 고장 나거나 보류된 운행편을 관제 관리자가 어떻게 하기로 했는지: 계속 기다림, 결행, 대체편 */
    public enum Disposition { CONTINUE, CANCEL, REPLACE }

    /** 요청의 결과. DELIVERED는 화물을 전달했거나 승객이 내린 것, NO_SHOW는 승객이나 보내는 사람이 나타나지 않은 것, RECOVERED는 현장요원이 화물을 꺼내 간 것, ALIGHTED는 승객이 고장 난 곳에서 내린 것 */
    public enum Result { DELIVERED, RETURNED, FAILED, NO_SHOW, RECOVERED, ALIGHTED }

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
        public boolean waitNotified; // 배차가 늦는다고 알렸음
        public boolean soonNotified; // 곧 도착한다고 알렸음
        public String token = newToken(); // 고객 화면의 열쇠. 아는 사람만 이 요청을 볼 수 있다
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 짐작할 수 없는 열쇠 */
    public static String newToken() {
        byte[] b = new byte[18];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().encodeToString(b);
    }

    /**
     * 사람이 차량과 만나 화물을 넘기거나 타고 내리는 곳 하나. 사람을 확인한 뒤 문을 열고, 마쳤다는 선언과 장치가 감지한 것(실증)이 맞으면 인계를 확정하고 문을 닫는다.
     * 문까지 닫혀야 차량이 떠난다.
     */
    public static class Contact {
        public enum Phase { WAITING, ARRIVED, OPENING, OPEN, DECLARED, CONFIRMED, DONE }

        public String who; // 여기서 만나는 사람
        public boolean staff; // 고객이 아니라 현장요원이나 거점 직원
        public String method; // 확인 방식 (pin, qr, app: 코드 없이 요청한 사람이 화면에서 연다)
        public boolean approved; // app 방식에서 요청한 사람이 문을 열라고 했음
        public String code; // 그 사람에게만 알려 주는 코드. 차량에는 검증 정보만 보낸다
        public Phase phase = Phase.WAITING;
        public Instant arrivedAt, openedAt, declaredAt, confirmedAt, doneAt;
        public Instant closingAt; // 닫으라고 명령한 때
        public String declaredBy; // 마쳤다고 알린 방법
        public Instant waitUntil; // 이때까지 사람이 나오지 않으면 더 기다릴지 정한다
        public int waitMin; // 늘린 것까지 기다리는 시간(분)
        public int extended; // 늘린 횟수
        public Instant comingAt; // 가고 있다고 답한 때
        public Boolean observed; // 장치가 감지했는지. 감지할 장치가 없으면 null
        public int wrong; // 틀린 코드를 받은 횟수
        public boolean told; // 지금 상태에서 풀어야 할 문제를 사람에게 알렸음
        public boolean escalated; // 풀리지 않아 운영자에게 알렸음
        public String notice; // 문이 닫히면 보낼 알림
        public boolean device; // 사람 없이 로봇과 무인보관함이 주고받음. 두 장치가 감지한 것으로 확정한다

        public static Contact of(String who, boolean staff, String method) {
            Contact c = new Contact();
            c.who = who;
            c.staff = staff;
            c.method = method;
            c.code = "app".equals(method) ? "" : "qr".equals(method) ? newToken() : "%06d".formatted(RANDOM.nextInt(1_000_000));
            return c;
        }

        /** 로봇과 무인보관함의 접점. 코드가 없다 */
        public static Contact device() {
            Contact c = of("로봇과 무인보관함", true, "app");
            c.code = null;
            c.device = true;
            return c;
        }

        /** 차량이 이 접점을 처음부터 다시 한다. 코드는 그대로 쓴다 */
        public void restart() {
            closingAt = null;
            approved = false;
            told = escalated = false;
            if (phase == Phase.CONFIRMED) return; // 닫기만 남았다
            phase = Phase.WAITING;
            arrivedAt = openedAt = declaredAt = confirmedAt = doneAt = null;
            declaredBy = null;
            observed = null;
            wrong = 0;
        }

        /** 다른 차량이 처음부터 다시 한다. 기다리는 시간도 새로 센다 */
        public void anew() {
            phase = Phase.WAITING;
            waitUntil = comingAt = null;
            waitMin = extended = 0;
            restart();
        }
    }

    /** 고장 난 차량의 승객이 고를 수 있는 것: 고칠 때까지 기다림, 다른 차량으로 갈아탐, 여기서 내림 */
    public enum Choice { CONTINUE, REASSIGN, ALIGHT }

    /** 교통약자가 타고 내릴 때 필요한 것. TIME은 시간만 더 두고, WHEELCHAIR는 휠체어로 탈 수 있는 차량을 보내고 시간도 더 둔다 */
    public enum Assist {
        TIME, WHEELCHAIR;

        /** 타고 내리는 데 더 두는 시간 */
        public static final int EXTRA_MIN = 3;
        /** 휠체어로 탈 수 있는 차량의 능력 */
        public static final String CAPABILITY = "passenger.wheelchair";
    }

    /** 호출형 운행. 한 팀만 태운다 */
    /** 사람에게 알린 것 */
    public record Notice(Instant at, String text) {}

    public static class Call extends Request {
        public int passengers;
        public Assist assist; // 타고 내릴 때 필요한 도움. 없으면 null
        public String guardianToken; // 보호자 화면의 열쇠. 부를 때 보호자를 정하지 않았거나 그만 보여 주기로 했으면 null
        public List<Notice> guardianNotices = new ArrayList<>(); // 보호자에게 알린 것
        public Instant reservedAt; // 바로 부른 호출이면 null
        public String plannedAgent; // 탑승 시각을 약속할 때 가기로 정한 차량. 예약이면 null
        public boolean onHold; // 보낼 차량이 없어 고객이 기다리기로 함
        public boolean endEarly; // 탄 뒤에 취소해 가까운 곳에서 내림
        public Instant latestPickup; // 이때까지 차량을 정하지 못하면 포기한다
        public int pickupMovedM, dropoffMovedM; // 정차 금지 구역이라 옮긴 거리
        public boolean onboard;
        public boolean stranded; // 고장 난 차량 안에서 대체 차량을 기다림
        public String strandedIn; // 그 고장 난 차량
        public Choice choice; // 고장 난 차량의 승객이 고른 것. 아직 고르지 않았으면 null
        public Instant chooseBy; // 이때까지 고르지 않으면 대신할 차량을 보낸다
        public Instant boardedAt;
        public Instant arrivedAt; // 탑승지에 도착한 때
        public int boardingWaitMin; // 승객이 나타나지 않을 때 기다리는 시간
        public boolean simNoPassenger; // 시뮬레이션: 승객이 나타나지 않음
    }

    /** 무인보관함의 칸 하나를 잡은 것 */
    public static class Cell {
        public String locker; // 보관함 id
        public String name;
        public int no; // 보관함 안의 칸 번호
        public String size;
        public double x, y; // 로봇이 서는 곳
        public boolean robotLed; // 로봇이 칸까지 스스로 여닫음. 아니면 플랫폼이 칸과 적재함에 따로 명령한다
        public boolean held; // 쓰기로 했거나 물품이 들어 있음
        public boolean full; // 물품이 들어 있음
        public Instant at; // 잡은 때
        public Instant keepUntil; // 이때까지 꺼내야 함

        public String key() {
            return locker + "#" + no;
        }

        /** 사람에게 알려 줄 자리 */
        public String place() {
            return name + " " + no + "번 칸";
        }

        public void release() {
            held = full = false;
        }
    }

    /** 배송로봇 임무의 화물과 진행 (노선 임무에는 없음) */
    public static class Delivery extends Request {
        public static final int URGENT = 1, NORMAL = 5, LOW = 9;

        public int priority = NORMAL; // 차량을 기다리는 차례 (1~9, 1이 가장 높음). 서비스의 기본값에서 시작하고 운영자가 바꾼다
        public double weightKg;
        public String size;
        public String temperature;
        public String handoverMethod;
        public boolean loaded; // 화물이 로봇에 실려 있음
        public boolean noShow; // 수령인이 나오지 않았음
        public String transferFrom; // 현장요원이 이 고장 난 로봇에서 화물을 꺼내 새 로봇에 옮겨 싣는 중
        public boolean returning; // 수령인이 없거나 취소해 화물을 되돌리는 중이거나 되돌렸음
        public boolean simNoRecipient; // 시뮬레이션: 수령인이 나타나지 않음
        public boolean pbv; // 배송로봇이 아니라 화물 PBV가 나르는 배송
        public Integer compartment; // PBV에서 이 화물이 쓰는 구획의 번호
        public String recipientToken = newToken(); // 받는 사람 화면의 열쇠. 받을 때 쓸 코드만 볼 수 있다
        public boolean returnToBase; // 수령인이 없으면 픽업지가 아니라 로봇 거점으로 가져간다
        public Cell from, to, back; // 보내는 분이 넣는 칸, 받는 분이 꺼내는 칸, 되돌려 놓은 칸. 문 앞이면 null
        public boolean keepTrying; // 화물을 이미 받았거나 변경을 받아들여, 기한이 지나도 로봇을 계속 찾는다
        public Instant callAt; // keepTrying이면 로봇을 찾기 시작한 때
        public StoreOrder order; // 가맹점에 낸 주문. 가게 주문이 아니면 null
        public List<StoreOrder> joined = new ArrayList<>(); // 이 배달에 함께 받으려는 다른 가게의 주문

        public static String priorityName(int p) {
            return p == URGENT ? "긴급" : p == NORMAL ? "보통" : p == LOW ? "낮음" : p + "등급";
        }

        /** 잡아 둔 보관함 칸 */
        public List<Cell> cells() {
            return Stream.of(from, to, back).filter(c -> c != null && c.held).toList();
        }

        /** 화물이 들어 있는 보관함 칸. 보관함에 없으면 null */
        public Cell stored() {
            return cells().stream().filter(c -> c.full).findFirst().orElse(null);
        }

        /** 처음 주문과 함께 받는 주문. 가게 주문이 아니면 비어 있다 */
        public List<StoreOrder> orders() {
            List<StoreOrder> out = new ArrayList<>();
            if (order != null) out.add(order);
            out.addAll(joined);
            return out;
        }
    }

    /** 가맹점에 낸 주문 하나. 가맹점이 받아들여야 로봇을 보낸다. */
    public static class StoreOrder {
        /** REQUESTED: 가맹점의 답을 기다림. CANCELLED: 고객이 취소했거나 따로 배달로 바뀜 */
        public enum OrderState { REQUESTED, ACCEPTED, REJECTED, CANCELLED }

        public String store; // 서비스 안의 가맹점 id
        public String name;
        public double x, y;
        public String items; // 고객이 적은 주문 내용
        public double weightKg;
        public OrderState state = OrderState.REQUESTED;
        public Instant askedAt;
        public int cookMin; // 조리 시간(분). 받아들일 때 가맹점이 정한다
        public Instant wantedAt; // 연계 주문이면 조리를 끝내면 좋은 때. 노선 승객이 내릴 때에 맞춘다
        public Instant readyAt; // 조리가 끝날 때
        public Instant callAt; // 이때부터 로봇을 찾는다. 조리가 끝날 때 닿게 한다
        public String reason; // 받지 않은 까닭
        public String contact; // 이 가게에서 싣는 접점
        public boolean loaded;
        public boolean lateNotified; // 답이 없거나 배차가 늦는다고 알렸음
        public String movedTo; // 함께 받지 못해 따로 만든 배달의 고객 화면 열쇠
        public boolean simAccepts; // 시뮬레이션: 가맹점이 저절로 받아들임
    }

    /** 연계 배송에서 화물이 거쳐 가는 길과 지금 있는 곳. delivery와 함께 있다 */
    public static class Relay {
        public String method; // 환적 방식 (common.schema.json의 transferMethod)
        public List<HubStop> hubs = new ArrayList<>(); // 지나는 순서대로
        public String locker;
        public Cell cell; // 보관함에서 쓰는 칸
        public String holder; // 화물을 싣고 있는 차량
        public String heldAt; // 차량에 없을 때 화물이 있는 곳의 이름. 아직 싣지 않았으면 null
        public String ridingIn; // 화물을 실은 로봇이 타고 있는 PBV
        public Instant detourAt; // 막힌 거점을 피할 길을 다음에 찾아볼 때. 막히지 않았으면 null
        public Ride ride; // 간선을 노선 운행편에 맡김. 이 임무에 배차한 PBV가 나르면 null
    }

    /** 간선을 고정노선 운행편에 맡긴 것. PBV는 시각표대로 다닐 뿐 이 화물을 기다리지 않는다 */
    public static class Ride {
        public List<String> services = new ArrayList<>(); // 간선으로 쓸 수 있는 노선 서비스
        public String key, outKey; // 싣는 운행편과 내리는 운행편. 아직 정하지 않았으면 null
        public String name; // 사람에게 보일 운행편의 이름
        public int board, alight; // 싣고 내리는 정류장의 순서 (RouteMissionPlanner.Visit.no)
        public Instant departs, arrives; // 시각표에서 싣는 정류장을 떠나고 내리는 정류장에 닿는 때
        public int bay; // 물품이나 로봇이 들어가는 구획
        public String agentId; // 지금 싣고 있는 PBV. 싣지 않았으면 null
        public Instant checkAt; // 운행편에 맞출 수 있는지 다음에 따져 볼 때
        public boolean told; // 실을 운행편이 없다고 알렸음
        public String trouble; // 물품이 어디 있는지 사람이 확인해 정해야 하는 까닭. 아니면 null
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
        public boolean ride; // 노선 운행편이 하는 일. 차량을 정하거나 주문을 보내지 않는다
        public String orderId;
        public int orderSeq;
        public Instant startedAt;
        public Instant endedAt;
        public boolean waitingReported;
        public boolean parked; // 함께 싣는 차량을 이미 정했고, 다른 배송의 일이 끝나 차례가 되기를 기다린다
        public List<String> syncWith = new ArrayList<>(); // 함께 시작해야 하는 다른 차량의 태스크
        public Integer waitMin; // 상대를 기다리는 최대 시간
        public String arriveWith; // 이 태스크가 끝날 때에 맞춰 도착하도록 늦춰 떠난다
        public List<String> staffHours = new ArrayList<>(); // 현장요원이 있어야 하는 태스크의 근무 시간
        public String hub; // 이 태스크를 하는 중계거점. 그곳으로 가는 길도 포함한다
        public String bay; // PBV가 이 태스크 동안 자리를 차지하는 중계거점. 그곳으로 가는 길도 포함한다
        public Instant readySince; // 상대를 기다리기 시작한 때

        /** 이 접점으로 가는 이동 단계. 없으면 -1 */
        public int lastMove(String key) {
            int end = steps.size();
            for (int i = 0; i < steps.size(); i++) if (key.equals(steps.get(i).contact())) end = i;
            for (int i = end - 1; i >= 0; i--) if (steps.get(i).type() == Step.Type.MOVE) return i;
            return -1;
        }
    }

    /** 예외 규칙을 실행하는 중인 기록. 재할당을 기다리는 동안 서버가 꺼져도 이어 갈 수 있게 저장한다. */
    public static class RuleRun {
        public String event;
        public String taskId;
        public String agentId;
        public int next;
        public boolean previousFailed;
        public Instant reassignUntil;
        public Instant chooseBy; // 노선 운행편: 이때까지 관제 관리자가 고르지 않으면 대체편을 낸다
        public Disposition choice;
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
    public String disposeFor; // 화물을 실은 채 고장 난 차량. 고치거나 화물을 어떻게 할지 정하기를 기다림
    public boolean returnWhenRepaired; // 고치면 배송을 잇지 않고 화물을 돌려준다
    public String cancelBy; // 취소를 받았지만 인계 중이라 끝나기를 기다림 (operator, customer). 아니면 null
    public boolean cancelled; // 화물을 실은 뒤에 취소해, 화물을 돌려주고 취소로 끝낸다
    public boolean withdrawn; // 시작하기 전에 설정이 바뀌어 새 임무로 대신함. 화면에는 보이지 않는다
    public boolean released; // 서비스를 중지해 떠난 회차까지만 운행함
    public String warning; // 계획 단계에서 발견한 문제 (차량 부족 등)
    public Instant startAt; // 첫 회차 출발
    public int toleranceSec;
    public List<String> allowedAgents = new ArrayList<>();
    public Agent.Odd serviceOdd;
    public boolean extra; // 시각표가 아니라 운행편 변경으로 만든 노선 임무 (임시편, 차량 교체)
    public Delivery delivery; // 배송 임무가 아니면 null
    public Relay relay; // 연계 배송이 아니면 null
    public Call call; // 호출 임무가 아니면 null
    public String simPerson; // 시뮬레이션: 받는 사람이나 승객의 행동 (SimulatorLink.Person). 보통이면 null
    public Map<String, Contact> contacts = new LinkedHashMap<>(); // 이름은 Step.contact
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

    /** 이 접점의 단계가 든 태스크 */
    public Task taskOf(String key) {
        return tasks.stream().filter(t -> t.steps.stream().anyMatch(s -> key.equals(s.contact()))).findFirst().orElseThrow();
    }

    /** 이 접점으로 가는 이동 단계가 든 태스크 */
    public Task goes(String key) {
        Task at = taskOf(key);
        List<Task> slot = slot(at.slot);
        for (int i = slot.indexOf(at); i >= 0; i--) if (slot.get(i).lastMove(key) >= 0) return slot.get(i);
        throw new IllegalStateException(id + ": " + key + "로 가는 단계가 없음");
    }

    public Trip trip(int index) {
        return trips.stream().filter(t -> t.index == index).findFirst().orElse(null);
    }

    public List<Task> slot(int slot) {
        return tasks.stream().filter(t -> t.slot == slot).toList();
    }
}
