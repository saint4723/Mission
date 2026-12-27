package io.github.saint4723.mobilityops.mission;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.Area;
import io.github.saint4723.mobilityops.config.ConfigLoader;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.mission.Mission.StoreOrder;

/** 배송 요청 한 건을 서비스 조건에 비추어 확인하고 배송로봇이나 화물 PBV의 임무로 만든다. 받을 수 없는 요청은 이유를 담아 거절한다. */
@Component
public class DeliveryPlanner {
    /** 서비스 설정에 최소 배터리 항목이 없어 예시 주문(examples/)과 같은 값을 쓴다 */
    private static final int MIN_BATTERY_PCT = 30;
    private static final int MAX_DEADLINE_MIN = 24 * 60;
    /** 고객은 음식의 무게를 모르므로 주문 하나를 이만큼으로 본다 */
    private static final double ORDER_KG = 2;
    private static final int ORDER_DEADLINE_MIN = 90, COOK_MIN = 15;

    public record Point(double x, double y) {}

    /**
     * @param hub         픽업할 거점 id. pickup을 주면 쓰지 않는다
     * @param noRecipient 수령인이 나타나지 않는 상황을 시험한다 (시뮬레이션)
     * @param fromLocker  보내는 분이 물품을 넣을 무인보관함. 주면 픽업지는 쓰지 않는다
     * @param toLocker    받는 분이 물품을 꺼낼 무인보관함. 주면 수령지는 쓰지 않는다
     */
    public record Request(String serviceId, String hub, Point pickup, Point destination, Double weightKg, String size, String temperature,
                          String handoverMethod, Integer deadlineMin, boolean noRecipient, String fromLocker, String toLocker) {
        public Request(String serviceId, String hub, Point pickup, Point destination, Double weightKg, String size, String temperature, String handoverMethod, Integer deadlineMin, boolean noRecipient) {
            this(serviceId, hub, pickup, destination, weightKg, size, temperature, handoverMethod, deadlineMin, noRecipient, null, null);
        }
    }

    /**
     * 가맹점에 내는 주문
     *
     * @param simAccepts 가맹점이 저절로 받아들이는 것을 시험한다 (시뮬레이션)
     * @param toLocker   받는 분이 물품을 꺼낼 무인보관함
     * @param wantedAt   연계 주문이면 조리를 끝내면 좋은 때. 아니면 null
     */
    public record Order(String serviceId, String store, String items, Point destination, String handoverMethod, boolean simAccepts, String toLocker, Instant wantedAt) {
        public Order(String serviceId, String store, String items, Point destination, String handoverMethod, boolean simAccepts, String toLocker) {
            this(serviceId, store, items, destination, handoverMethod, simAccepts, toLocker, null);
        }

        public Order(String serviceId, String store, String items, Point destination, String handoverMethod, boolean simAccepts) {
            this(serviceId, store, items, destination, handoverMethod, simAccepts, null);
        }
    }

    /** 가맹점 주문 한 건을 배달 임무로 만든다. 가맹점이 받아들일 때까지 로봇을 보내지 않는다. */
    public Mission plan(ConfigSnapshot cfg, Order q, Instant now, int run, int no, Lockers.Ledger cells) {
        StoreOrder o = storeOrder(cfg, q, now);
        Map<String, Object> block = Docs.map(service(cfg, q.serviceId()), "robotDelivery");
        List<String> sizes = ConfigSnapshot.strings(block.get("sizes"));
        Request r = new Request(q.serviceId(), null, new Point(o.x, o.y), q.destination(), o.weightKg, List.of("S", "M", "L").stream().filter(sizes::contains).findFirst().orElseThrow(),
                temperatures(block).getFirst(), q.handoverMethod(), ORDER_DEADLINE_MIN, false, null, q.toLocker());
        return plan(cfg, r, o, now, run, no, cells);
    }

    /** 가맹점에 낼 주문. 받을 수 없으면 거절한다 */
    public StoreOrder storeOrder(ConfigSnapshot cfg, Order q, Instant now) {
        Map<String, Object> svc = service(cfg, q.serviceId());
        Map<String, Object> store = Docs.maps(Docs.map(svc, "robotDelivery"), "stores").stream().filter(s -> s.get("id").equals(q.store())).findFirst().orElse(null);
        require(store != null, "주문할 가게를 골라 주세요");
        String items = q.items() == null ? "" : q.items().strip();
        require(!items.isEmpty() && items.length() <= 300, "주문 내용을 300자 안으로 적어 주세요");
        StoreOrder o = new StoreOrder();
        o.store = q.store();
        o.name = Docs.str(store, "name");
        o.x = Docs.num(Docs.get(store, "location", "x"));
        o.y = Docs.num(Docs.get(store, "location", "y"));
        o.items = items;
        o.weightKg = Math.min(ORDER_KG, Docs.num(Docs.get(svc, "robotDelivery", "maxWeightKg")));
        o.askedAt = now;
        o.cookMin = store.get("cookMin") instanceof Number n ? n.intValue() : COOK_MIN;
        o.contact = TemplateExpander.PICKUP;
        o.simAccepts = q.simAccepts();
        o.wantedAt = q.wantedAt();
        return o;
    }

    public Mission plan(ConfigSnapshot cfg, Request q, Instant now, int run, int no, Lockers.Ledger cells) {
        return plan(cfg, q, null, now, run, no, cells);
    }

    private Mission plan(ConfigSnapshot cfg, Request q, StoreOrder order, Instant now, int run, int no, Lockers.Ledger cells) {
        Map<String, Object> svc = service(cfg, q.serviceId());
        Map<String, Object> block = block(svc);
        boolean pbv = pbv(svc);
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        String closed = ConfigSnapshot.closed(svc, local);
        require(closed == null, closed);

        require(q.weightKg() != null && q.weightKg() > 0, "무게를 넣어 주세요");
        double max = Docs.num(block.get("maxWeightKg"));
        require(q.weightKg() <= max, "무게는 " + number(max) + "kg까지 받습니다");
        String temperature = q.temperature() == null ? "ambient" : q.temperature();
        require(ConfigSnapshot.strings(block.get("sizes")).contains(q.size()), "이 서비스가 받지 않는 크기입니다: " + q.size());
        require(temperatures(block).contains(temperature), "이 서비스가 받지 않는 온도 조건입니다: " + temperature);
        List<String> methods = ConfigSnapshot.strings(block.get("handoverMethods"));
        String method = q.handoverMethod() == null ? methods.getFirst() : q.handoverMethod();
        require(methods.contains(method), "이 서비스가 쓰지 않는 인증 방식입니다: " + method);
        require(q.deadlineMin() != null && q.deadlineMin() > 0 && q.deadlineMin() <= MAX_DEADLINE_MIN, "기한은 1분에서 " + MAX_DEADLINE_MIN + "분 사이로 넣어 주세요");

        Mission.Delivery d = new Mission.Delivery();
        d.no = no;
        d.requestedAt = now;
        d.pbv = pbv;
        d.priority = priority(block);
        Mission.Cell from = blank(q.fromLocker()) ? null : Lockers.pick(cfg, q.serviceId(), q.fromLocker(), q.size(), temperature, cells, now);
        Mission.Cell to = null;
        if (!blank(q.toLocker())) {
            require(!q.toLocker().equals(q.fromLocker()), "보내는 곳과 받는 곳을 다른 보관함으로 골라 주세요");
            to = Lockers.pick(cfg, q.serviceId(), q.toLocker(), q.size(), temperature, cells, now);
        }
        if (from != null) {
            d.pickupX = from.x;
            d.pickupY = from.y;
            d.pickupName = from.name;
        } else if (q.pickup() != null) {
            Point at = pbv ? stop(svc, q.pickup(), "픽업지") : q.pickup();
            d.pickupX = at.x();
            d.pickupY = at.y();
            d.pickupName = order == null ? "픽업지" : order.name;
        } else {
            require(q.hub() != null && ConfigSnapshot.strings(block.get("hubs")).contains(q.hub()), "픽업할 곳을 골라 주세요");
            Map<String, Object> hub = cfg.sites().get(q.hub());
            d.pickupX = Docs.num(Docs.get(hub, "location", "x"));
            d.pickupY = Docs.num(Docs.get(hub, "location", "y"));
            d.pickupName = Docs.str(hub, "name");
        }
        require(to != null || q.destination() != null, "수령지를 골라 주세요");
        Point end = to != null ? new Point(to.x, to.y) : pbv ? stop(svc, q.destination(), "수령지") : q.destination();
        d.destX = end.x();
        d.destY = end.y();
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        require(Area.contains(area, d.pickupX, d.pickupY), "픽업지가 서비스 구역 밖입니다");
        require(Area.contains(area, d.destX, d.destY), "수령지가 서비스 구역 밖입니다");
        d.weightKg = q.weightKg();
        d.size = q.size();
        d.temperature = temperature;
        d.handoverMethod = method;
        d.deadline = now.plus(Duration.ofMinutes(q.deadlineMin()));
        d.simNoRecipient = q.noRecipient();
        d.order = order;

        Mission m = new Mission();
        m.run = run;
        m.id = "R" + run + "-" + q.serviceId() + "-D" + no;
        m.serviceId = q.serviceId();
        m.title = (pbv ? "화물 " : order == null ? "배송 " : "배달 ") + no + "번";
        m.startAt = now;
        m.delivery = d;
        m.serviceOdd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        require(m.serviceOdd != null && !m.serviceOdd.zones().isEmpty(), "서비스에 ODD 구역이 없어 요청을 받을 수 없습니다. 서비스 에디터에서 ODD 구역을 정해 주세요");
        m.allowedAgents = new ArrayList<>(cfg.assignedAgents(q.serviceId(), local.toLocalDate(), local.toLocalTime()));
        require(!m.allowedAgents.isEmpty(), "지금 이 서비스에 배정된 " + (pbv ? "PBV가" : "로봇이") + " 없습니다");

        String zone = m.serviceOdd.zones().getFirst();
        String tplName = ConfigLoader.templateOf(svc);
        Map<String, Object> tpl = cfg.templates().get(tplName);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pickup", Map.of("x", d.pickupX, "y", d.pickupY, "name", d.pickupName));
        params.put("destination", Map.of("x", d.destX, "y", d.destY, "name", "수령지"));
        params.put("parcel", Map.of("weightKg", d.weightKg, "size", d.size, "temperature", d.temperature));
        params.put("deadline", d.deadline);
        params.put("handoverMethod", method);
        params.put("handoverWaitMin", block.get("handoverWaitMin"));
        params.put("minBatteryPct", MIN_BATTERY_PCT);
        params.put("oddZone", zone);
        m.template = tplName + "@" + Docs.str(tpl, "metadata", "version");
        TemplateExpander.expand(m, tpl, params, null, Docs.num(Docs.get(cfg.zones().get(zone), "maxSpeedKph")));
        if (from != null) Lockers.pickUpAt(m, from);
        if (to != null) Lockers.deliverTo(m, to);

        Map<String, String> unfit = new LinkedHashMap<>();
        for (String id : m.allowedAgents) {
            Agent a = cfg.agents().get(id);
            String why = FleetRegistry.unfit(a, FleetRegistry.need(m, m.tasks.getFirst()));
            if (why != null) unfit.put(id, why);
        }
        if (unfit.size() == m.allowedAgents.size()) throw new Rejected("이 화물을 나를 수 있는 " + (pbv ? "PBV가" : "로봇이") + " 없습니다", ": " + unfit);
        List<String> outside = new ArrayList<>();
        // 거점이 구역 밖인 것은 설정을 읽을 때 한 번 알린다
        if ((q.pickup() != null || from != null) && !inZones(cfg, m.serviceOdd, d.pickupX, d.pickupY)) outside.add("픽업지");
        if (!inZones(cfg, m.serviceOdd, d.destX, d.destY)) outside.add("수령지");
        if (!outside.isEmpty()) m.warning = String.join("와 ", outside) + "가 서비스 ODD 구역 밖에 있음";
        return m;
    }

    /** 이 서비스의 차량이 설 수 있는, p에서 가장 가까운 곳. 배송로봇은 어디에나 선다 */
    public static Point stop(ConfigSnapshot cfg, String serviceId, Point p) {
        Map<String, Object> svc = cfg.services().get(serviceId);
        return pbv(svc) ? stop(svc, p, "고른 곳") : p;
    }

    private static Point stop(Map<String, Object> svc, Point p, String what) {
        require(Area.contains(Docs.maps(svc, "area"), p.x(), p.y()), what + "가 서비스 구역 밖입니다");
        Point at = CallPlanner.stoppable(svc, block(svc), p);
        require(at != null, what + " 가까이에 정차할 수 있는 곳이 없습니다");
        return at;
    }

    /** 시험용 무작위 요청. 거점에서 싣고(화물 PBV는 아무 곳에서나), 서비스 구역이면서 되도록 ODD 구역인 곳으로 보낸다. */
    public Request random(ConfigSnapshot cfg, String serviceId) {
        Map<String, Object> svc = service(cfg, serviceId);
        Map<String, Object> block = block(svc);
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        Agent.Odd odd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        var r = ThreadLocalRandom.current();
        Point to = randomPoint(cfg, area, odd);
        double max = Math.min(10, Docs.num(block.get("maxWeightKg")));
        return new Request(serviceId, pbv(svc) ? null : pick(ConfigSnapshot.strings(block.get("hubs"))), pbv(svc) ? randomPoint(cfg, area, odd) : null, to, Math.max(0.1, Math.round(r.nextDouble() * max * 10) / 10.0),
                pick(ConfigSnapshot.strings(block.get("sizes"))), pick(temperatures(block)), pick(ConfigSnapshot.strings(block.get("handoverMethods"))), 60 + 10 * r.nextInt(7), false);
    }

    /** 구역 안의 한 점. 되도록 ODD 구역 안에서 고른다 */
    static Point randomPoint(ConfigSnapshot cfg, List<Map<String, Object>> area, Agent.Odd odd) {
        double x0 = area.stream().mapToDouble(p -> Docs.num(p.get("x"))).min().orElseThrow(), x1 = area.stream().mapToDouble(p -> Docs.num(p.get("x"))).max().orElseThrow();
        double y0 = area.stream().mapToDouble(p -> Docs.num(p.get("y"))).min().orElseThrow(), y1 = area.stream().mapToDouble(p -> Docs.num(p.get("y"))).max().orElseThrow();
        var r = ThreadLocalRandom.current();
        Point to = null;
        for (int i = 0; i < 1000; i++) {
            Point p = new Point(x0 + r.nextDouble() * (x1 - x0), y0 + r.nextDouble() * (y1 - y0));
            if (!Area.contains(area, p.x(), p.y())) continue;
            to = p;
            if (odd == null || inZones(cfg, odd, p.x(), p.y())) break;
        }
        return to;
    }

    public static boolean inZones(ConfigSnapshot cfg, Agent.Odd odd, double x, double y) {
        return odd.zones().stream().anyMatch(z -> Area.contains(Docs.maps(cfg.zones().get(z), "area"), x, y));
    }

    public static int priority(Map<String, Object> block) {
        return block.get("priority") instanceof Number n ? n.intValue() : Mission.Delivery.NORMAL;
    }

    public static List<String> temperatures(Map<String, Object> robotDelivery) {
        return robotDelivery.containsKey("temperatures") ? ConfigSnapshot.strings(robotDelivery.get("temperatures")) : List.of("ambient");
    }

    private static boolean pbv(Map<String, Object> svc) {
        return "pbv-delivery".equals(svc.get("serviceType"));
    }

    /** 화물 조건이 적힌 부분 */
    public static Map<String, Object> block(Map<String, Object> svc) {
        return Docs.map(svc, pbv(svc) ? "pbvDelivery" : "robotDelivery");
    }

    private static Map<String, Object> service(ConfigSnapshot cfg, String id) {
        Map<String, Object> svc = cfg == null || id == null ? null : cfg.services().get(id);
        require(svc != null && ("robot-delivery".equals(svc.get("serviceType")) || pbv(svc)), "배송 서비스가 아닙니다: " + id);
        return svc;
    }

    static <T> T pick(List<T> list) {
        return list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static String number(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
