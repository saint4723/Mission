package io.github.saint4723.mobilityops.mission;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.assign.Planner;
import io.github.saint4723.mobilityops.config.Area;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.road.RoadNetwork;

/** 호출 한 건(한 팀)을 서비스 조건에 비추어 확인하고 호출형 운행 임무로 만든다. 받을 수 없는 호출은 이유를 담아 거절한다. */
@Component
public class CallPlanner {
    /** 서비스 설정에 최소 배터리 항목이 없어 배송로봇과 같은 값을 쓴다 */
    private static final int MIN_BATTERY_PCT = 30;
    private static final int DEFAULT_WAIT_MIN = 15;
    private static final int DEFAULT_BOARDING_WAIT_MIN = 5;
    /** 정차 금지 구역 경계에서 이만큼(m) 떨어진 곳에 세운다 */
    private static final double CLEARANCE = 5;
    private static final double MIN_TRIP_M = 50;
    /** 걸어갈 만한 거리(직선)와, 승차점 사이의 거리 */
    private static final double WALK_M = 300, APART_M = 80;
    private static final int NEAREST = 10;
    private static final double WALK_KPH = 4;
    /** 이만큼(m) 안이면 고른 곳이 바로 그곳이라고 본다 */
    private static final double SAME_M = 3;
    /** 길망이 없을 때 직선 거리에 곱해 걷는 거리를 어림한다 */
    private static final double DETOUR = 1.3;

    /** 타거나 내릴 수 있는 곳(가상 승차점). name은 노선 정류장일 때만 있고, walkM은 승객이 있는 곳이나 목적지에서 걷는 거리 */
    public record StopPoint(Point at, String name, int walkM) {
        public int walkMin() {
            return Math.max(1, (int) Math.ceil(walkM * 0.06 / WALK_KPH));
        }
    }

    private final Planner planner;

    public CallPlanner(Planner planner) {
        this.planner = planner;
    }

    /**
     * @param pickupTime 예약한 탑승 시각(한국 시각). 바로 부르면 null
     * @param assist 타고 내릴 때 필요한 도움. 없으면 null
     */
    public record Request(String serviceId, Point pickup, Point dropoff, Integer passengers, LocalDateTime pickupTime, boolean noPassenger, Mission.Assist assist) {
        public Request(String serviceId, Point pickup, Point dropoff, Integer passengers, LocalDateTime pickupTime, boolean noPassenger) {
            this(serviceId, pickup, dropoff, passengers, pickupTime, noPassenger, null);
        }

        public Request(String serviceId, Point pickup, Point dropoff, Integer passengers, LocalDateTime pickupTime) {
            this(serviceId, pickup, dropoff, passengers, pickupTime, false);
        }
    }

    /** 임무를 만든다. 바로 부른 호출의 탑승 예정 시각(deadline)은 차량 상황을 보고 PlatformService가 정한다. */
    public Mission plan(ConfigSnapshot cfg, Request q, Instant now, int run, int no) {
        Map<String, Object> svc = service(cfg, q.serviceId());
        Map<String, Object> block = Docs.map(svc, "drt");
        Mission.Call c = new Mission.Call();
        c.no = no;
        c.requestedAt = now;
        if (q.pickupTime() != null) {
            int ahead = block.get("advanceBookingMin") instanceof Number n ? n.intValue() : 0;
            c.reservedAt = q.pickupTime().atZone(RouteMissionPlanner.KST).toInstant();
            require(ahead > 0, "이 서비스는 예약을 받지 않습니다. 탑승 시각을 비우고 불러 주세요");
            require(c.reservedAt.isAfter(now), "예약 시각이 이미 지났습니다");
            require(!c.reservedAt.isAfter(now.plus(Duration.ofMinutes(ahead))), "예약은 " + (ahead % 60 == 0 ? ahead / 60 + "시간" : ahead + "분") + " 뒤까지만 받습니다");
        }
        Instant at = c.reservedAt == null ? now : c.reservedAt;
        ZonedDateTime local = at.atZone(RouteMissionPlanner.KST);
        String closed = ConfigSnapshot.closed(svc, local);
        require(closed == null, closed);

        int max = block.get("maxPartySize") instanceof Number n ? n.intValue() : Integer.MAX_VALUE;
        require(q.passengers() != null && q.passengers() > 0, "탑승 인원을 넣어 주세요");
        require(q.passengers() <= max, "한 번에 " + max + "명까지 탈 수 있습니다");
        c.passengers = q.passengers();
        require(q.pickup() != null, "탑승지를 골라 주세요");
        require(q.dropoff() != null, "하차지를 골라 주세요");
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        require(Area.contains(area, q.pickup().x(), q.pickup().y()), "탑승지가 서비스 구역 밖입니다");
        require(Area.contains(area, q.dropoff().x(), q.dropoff().y()), "하차지가 서비스 구역 밖입니다");
        Point from = spot(cfg, svc, q.pickup()), to = spot(cfg, svc, q.dropoff());
        require(from != null, "탑승지 가까이에 정차할 수 있는 곳이 없습니다");
        require(to != null, "하차지 가까이에 정차할 수 있는 곳이 없습니다");
        require(distance(from, to) >= MIN_TRIP_M, "탑승지와 하차지가 너무 가깝습니다");
        c.pickupName = "탑승지";
        c.pickupX = from.x();
        c.pickupY = from.y();
        c.destX = to.x();
        c.destY = to.y();
        c.pickupMovedM = (int) Math.round(distance(from, q.pickup()));
        c.dropoffMovedM = (int) Math.round(distance(to, q.dropoff()));
        int wait = block.get("maxWaitMin") instanceof Number n ? n.intValue() : DEFAULT_WAIT_MIN;
        c.latestPickup = at.plus(Duration.ofMinutes(wait));
        c.deadline = c.reservedAt == null ? c.latestPickup : c.reservedAt;

        c.boardingWaitMin = block.get("boardingWaitMin") instanceof Number n ? n.intValue() : DEFAULT_BOARDING_WAIT_MIN;
        c.assist = q.assist();
        if (c.assist != null) c.boardingWaitMin += Mission.Assist.EXTRA_MIN;
        c.simNoPassenger = q.noPassenger();

        Mission m = new Mission();
        m.run = run;
        m.id = "R" + run + "-" + q.serviceId() + "-C" + no;
        m.serviceId = q.serviceId();
        m.title = "호출 " + no + "번";
        m.startAt = at;
        m.call = c;
        m.serviceOdd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        m.allowedAgents = new ArrayList<>(cfg.assignedAgents(q.serviceId(), local.toLocalDate(), local.toLocalTime()));
        require(!m.allowedAgents.isEmpty(), (c.reservedAt == null ? "지금" : "그 시각에") + " 이 서비스에 배정된 차량이 없습니다");

        String tplName = ConfigLoader.templateOf(svc);
        Map<String, Object> tpl = cfg.templates().get(tplName);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("service", q.serviceId());
        params.put("pickup", Map.of("x", c.pickupX, "y", c.pickupY, "name", "탑승지"));
        params.put("dropoff", Map.of("x", c.destX, "y", c.destY, "name", "하차지"));
        params.put("passengers", c.passengers);
        params.put("requestedPickupTime", c.reservedAt);
        params.put("maxWaitMin", wait);
        params.put("boardingWaitMin", c.boardingWaitMin);
        m.template = tplName + "@" + Docs.str(tpl, "metadata", "version");
        Double kph = m.serviceOdd == null || m.serviceOdd.zones().isEmpty() ? null : Docs.num(Docs.get(cfg.zones().get(m.serviceOdd.zones().getFirst()), "maxSpeedKph"));
        TemplateExpander.expand(m, tpl, params, null, kph);
        if (c.reservedAt != null) promise(m, c.reservedAt);
        Mission.Task first = m.tasks.getFirst();
        if (first.minBatteryPct == null) first.minBatteryPct = MIN_BATTERY_PCT;
        if (c.assist == Mission.Assist.WHEELCHAIR) m.tasks.forEach(t -> t.requires.add(Mission.Assist.CAPABILITY));

        Map<String, String> unfit = new LinkedHashMap<>();
        for (String id : m.allowedAgents) {
            String why = FleetRegistry.unfit(cfg.agents().get(id), FleetRegistry.need(m, first));
            if (why != null) unfit.put(id, why);
        }
        require(c.assist != Mission.Assist.WHEELCHAIR || m.allowedAgents.stream().anyMatch(id -> cfg.agents().get(id).capabilities().contains(Mission.Assist.CAPABILITY)), "이 서비스에는 휠체어로 탈 수 있는 차량이 없습니다");
        if (unfit.size() == m.allowedAgents.size()) throw new Rejected("이 호출을 맡을 수 있는 차량이 없습니다", ": " + unfit);
        if (m.serviceOdd != null && !m.serviceOdd.zones().isEmpty()) {
            List<String> outside = new ArrayList<>();
            if (!DeliveryPlanner.inZones(cfg, m.serviceOdd, c.pickupX, c.pickupY)) outside.add("탑승지");
            if (!DeliveryPlanner.inZones(cfg, m.serviceOdd, c.destX, c.destY)) outside.add("하차지");
            if (!outside.isEmpty()) m.warning = String.join("와 ", outside) + "가 서비스 ODD 구역 밖에 있음";
        }
        return m;
    }

    /** 탑승 예정 시각을 약속한다. 미탑승으로 보기까지의 시간은 이 시각보다 일찍 도착해도 이 시각부터 센다. 예약이면 승객이 일찍 타도 이 시각까지 떠나지 않는다. */
    public static void promise(Mission m, Instant until) {
        m.call.deadline = until;
        for (Mission.Task t : m.tasks) {
            for (int i = 0; i < t.steps.size(); i++) {
                if (t.steps.get(i).type() != Step.Type.WAIT_PASSENGERS) continue;
                t.steps.set(i, t.steps.get(i).until(until));
                if (m.call.reservedAt != null) t.steps.add(i, Step.act(Step.Type.WAIT_UNTIL, null, until, null));
                return;
            }
        }
    }

    /** 이 서비스의 차량이 설 수 있는, p에서 가장 가까운 곳 */
    public static Point stop(ConfigSnapshot cfg, String serviceId, Point p) {
        Map<String, Object> svc = service(cfg, serviceId);
        require(Area.contains(Docs.maps(svc, "area"), p.x(), p.y()), "서비스 구역 밖입니다");
        Point at = stoppable(svc, Docs.map(svc, "drt"), p);
        require(at != null, "가까이에 정차할 수 있는 곳이 없습니다");
        return at;
    }

    /** p에서 걸어가 타거나 내려서 p로 걸어갈 수 있는 곳을 걷는 거리가 짧은 순서로 추천한다. 갈 만한 곳이 없으면 비어 있다 */
    public List<StopPoint> recommend(ConfigSnapshot cfg, String serviceId, Point p) {
        Map<String, Object> svc = service(cfg, serviceId);
        require(Area.contains(Docs.maps(svc, "area"), p.x(), p.y()), "서비스 구역 밖입니다");
        return recommend(cfg, svc, p);
    }

    private List<StopPoint> recommend(ConfigSnapshot cfg, Map<String, Object> svc, Point p) {
        Map<String, Object> block = Docs.map(svc, "drt");
        if (cfg.roads() == null) {
            Point at = stoppable(svc, block, p);
            return at == null ? List.of() : List.of(new StopPoint(at, null, walk(cfg, at, p)));
        }
        List<List<Map<String, Object>>> no = noStop(block);
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        List<StopPoint> near = new ArrayList<>();
        stops(cfg).forEach((at, name) -> {
            if (distance(at, p) <= WALK_M && free(area, no, at)) near.add(new StopPoint(at, name, walk(cfg, at, p)));
        });
        int stops = near.size();
        for (double[] c : cfg.roads().curbs(p.x(), p.y(), WALK_M)) {
            if (near.size() - stops >= NEAREST) break;
            Point at = new Point(c[0], c[1]);
            if (free(area, no, at) && near.stream().allMatch(s -> distance(s.at(), at) >= APART_M)) near.add(new StopPoint(at, null, walk(cfg, at, p)));
        }
        return Planner.askPoints(planner, near.stream().sorted(Comparator.comparingInt(StopPoint::walkM)).toList());
    }

    /** 승객이 고른 곳. 추천한 곳처럼 차도 위나 정류장이면 그대로, 아니면 걸어서 가장 가까운 승차점. 없으면 null */
    private Point spot(ConfigSnapshot cfg, Map<String, Object> svc, Point p) {
        boolean ready = cfg.roads() != null && (cfg.roads().offRoad(RoadNetwork.Mode.CAR, p.x(), p.y()) <= SAME_M || stops(cfg).keySet().stream().anyMatch(s -> distance(s, p) <= SAME_M));
        if (ready && free(Docs.maps(svc, "area"), noStop(Docs.map(svc, "drt")), p)) return p;
        List<StopPoint> best = recommend(cfg, svc, p);
        return best.isEmpty() ? null : best.getFirst().at();
    }

    /** 운행 중에 바꾸거나 더한 곳에 가장 가까운 승차점 */
    public Point spot(ConfigSnapshot cfg, String serviceId, Point p) {
        Map<String, Object> svc = service(cfg, serviceId);
        require(Area.contains(Docs.maps(svc, "area"), p.x(), p.y()), "서비스 구역 밖입니다");
        Point at = spot(cfg, svc, p);
        require(at != null, "가까이에 정차할 수 있는 곳이 없습니다");
        return at;
    }

    /** 고정노선의 정류장. 노선으로 갈아타는 승객이 타고 내리기 좋다 */
    private static Map<Point, String> stops(ConfigSnapshot cfg) {
        Map<Point, String> out = new LinkedHashMap<>();
        cfg.routes().values().forEach(r -> Docs.maps(r, "stops").forEach(s -> out.putIfAbsent(new Point(Docs.num(Docs.get(s, "location", "x")), Docs.num(Docs.get(s, "location", "y"))), Docs.str(s, "name"))));
        return out;
    }

    private static int walk(ConfigSnapshot cfg, Point from, Point to) {
        double sec = cfg.roads() == null ? Double.NaN : cfg.roads().seconds(RoadNetwork.Mode.WALK, WALK_KPH, from.x(), from.y(), to.x(), to.y());
        return (int) Math.round(Double.isNaN(sec) ? distance(from, to) * DETOUR : sec * WALK_KPH / 3.6);
    }

    private static List<List<Map<String, Object>>> noStop(Map<String, Object> block) {
        return Docs.maps(block, "noStopZones").stream().map(z -> Docs.maps(z, "area")).toList();
    }

    /** 시험용 무작위 호출 */
    public Request random(ConfigSnapshot cfg, String serviceId) {
        Map<String, Object> svc = service(cfg, serviceId);
        Agent.Odd odd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        Point from = DeliveryPlanner.randomPoint(cfg, area, odd), to = from;
        for (int i = 0; i < 50 && distance(from, to) < 300; i++) to = DeliveryPlanner.randomPoint(cfg, area, odd);
        int max = Docs.get(svc, "drt", "maxPartySize") instanceof Number n ? n.intValue() : 4;
        return new Request(serviceId, from, to, 1 + ThreadLocalRandom.current().nextInt(max), null);
    }

    /** 정차 금지 구역이면 가장 가까운 정차 가능 지점. 금지 구역의 경계를 따라가며 찾는다. 없으면 null */
    static Point stoppable(Map<String, Object> svc, Map<String, Object> block, Point p) {
        List<List<Map<String, Object>>> no = noStop(block);
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        if (free(area, no, p)) return p;
        Point best = null;
        for (List<Map<String, Object>> z : no) {
            for (int i = 0; i < z.size(); i++) {
                Map<String, Object> a = z.get(i), b = z.get((i + 1) % z.size());
                double ax = Docs.num(a.get("x")), ay = Docs.num(a.get("y")), dx = Docs.num(b.get("x")) - ax, dy = Docs.num(b.get("y")) - ay;
                double len = Math.hypot(dx, dy);
                if (len == 0) continue;
                int n = (int) Math.ceil(len);
                double foot = Math.clamp(((p.x() - ax) * dx + (p.y() - ay) * dy) / (len * len), 0, 1);
                for (int k = -1; k <= n; k++) {
                    double u = k < 0 ? foot : (double) k / n;
                    for (int side = -1; side <= 1; side += 2) {
                        Point c = new Point(ax + dx * u - dy / len * CLEARANCE * side, ay + dy * u + dx / len * CLEARANCE * side);
                        if ((best == null || distance(c, p) < distance(best, p)) && free(area, no, c)) best = c;
                    }
                }
            }
        }
        return best;
    }

    private static boolean free(List<Map<String, Object>> area, List<List<Map<String, Object>>> no, Point p) {
        return Area.contains(area, p.x(), p.y()) && no.stream().noneMatch(z -> Area.contains(z, p.x(), p.y()));
    }

    private static double distance(Point a, Point b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    private static Map<String, Object> service(ConfigSnapshot cfg, String id) {
        Map<String, Object> svc = cfg == null || id == null ? null : cfg.services().get(id);
        require(svc != null && "drt".equals(svc.get("serviceType")), "호출형 서비스가 아닙니다: " + id);
        return svc;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
