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

/** 배송 요청 한 건을 서비스 조건에 비추어 확인하고 배송로봇 임무로 만든다. 받을 수 없는 요청은 이유를 담아 거절한다. */
@Component
public class DeliveryPlanner {
    /** 서비스 설정에 최소 배터리 항목이 없어 예시 주문(examples/)과 같은 값을 쓴다 */
    private static final int MIN_BATTERY_PCT = 30;
    private static final int MAX_DEADLINE_MIN = 24 * 60;

    public record Point(double x, double y) {}

    /**
     * @param hub         픽업할 거점 id. pickup을 주면 쓰지 않는다
     * @param noRecipient 수령인이 나타나지 않는 상황을 시험한다 (시뮬레이션)
     */
    public record Request(String serviceId, String hub, Point pickup, Point destination, Double weightKg, String size, String temperature,
                          String handoverMethod, Integer deadlineMin, boolean noRecipient) {}

    public Mission plan(ConfigSnapshot cfg, Request q, Instant now, int run, int no) {
        Map<String, Object> svc = service(cfg, q.serviceId());
        Map<String, Object> block = Docs.map(svc, "robotDelivery");
        ZonedDateTime local = now.atZone(RouteMissionPlanner.KST);
        int minute = local.toLocalTime().toSecondOfDay() / 60;
        List<Map<String, Object>> today = Docs.maps(svc, "hours").stream().filter(h -> ConfigSnapshot.strings(h.get("days")).contains(ConfigSnapshot.day(local.toLocalDate()))).toList();
        require(today.stream().anyMatch(h -> minute >= ConfigSnapshot.minutes(h.get("from")) && minute < ConfigSnapshot.minutes(h.get("to"))),
                today.isEmpty() ? "오늘은 운영하지 않는 요일입니다"
                        : "지금은 운영 시간이 아닙니다 (오늘 " + String.join(", ", today.stream().map(h -> h.get("from") + "~" + h.get("to")).toList()) + ")");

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
        if (q.pickup() != null) {
            d.pickupX = q.pickup().x();
            d.pickupY = q.pickup().y();
            d.pickupName = "픽업지";
        } else {
            require(q.hub() != null && ConfigSnapshot.strings(block.get("hubs")).contains(q.hub()), "픽업할 곳을 골라 주세요");
            Map<String, Object> hub = cfg.sites().get(q.hub());
            d.pickupX = Docs.num(Docs.get(hub, "location", "x"));
            d.pickupY = Docs.num(Docs.get(hub, "location", "y"));
            d.pickupName = Docs.str(hub, "name");
        }
        require(q.destination() != null, "수령지를 골라 주세요");
        d.destX = q.destination().x();
        d.destY = q.destination().y();
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        require(Area.contains(area, d.pickupX, d.pickupY), "픽업지가 서비스 구역 밖입니다");
        require(Area.contains(area, d.destX, d.destY), "수령지가 서비스 구역 밖입니다");
        d.weightKg = q.weightKg();
        d.size = q.size();
        d.temperature = temperature;
        d.handoverMethod = method;
        d.deadline = now.plus(Duration.ofMinutes(q.deadlineMin()));
        d.simNoRecipient = q.noRecipient();

        Mission m = new Mission();
        m.run = run;
        m.id = "R" + run + "-" + q.serviceId() + "-D" + no;
        m.serviceId = q.serviceId();
        m.title = "배송 " + no + "번";
        m.startAt = now;
        m.delivery = d;
        m.serviceOdd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        require(m.serviceOdd != null && !m.serviceOdd.zones().isEmpty(), "서비스에 ODD 구역이 없어 요청을 받을 수 없습니다. 서비스 에디터에서 ODD 구역을 정해 주세요");
        m.allowedAgents = new ArrayList<>(cfg.assignedAgents(q.serviceId(), local.toLocalDate(), local.toLocalTime()));
        require(!m.allowedAgents.isEmpty(), "지금 이 서비스에 배정된 로봇이 없습니다");

        String zone = m.serviceOdd.zones().getFirst();
        String tplName = ConfigLoader.templateOf(svc);
        Map<String, Object> tpl = cfg.templates().get(tplName);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pickup", Map.of("x", d.pickupX, "y", d.pickupY, "name", d.pickupName));
        params.put("destination", Map.of("x", d.destX, "y", d.destY, "name", "수령지"));
        params.put("parcel", Map.of("weightKg", d.weightKg, "size", d.size, "temperature", d.temperature));
        params.put("deadline", d.deadline);
        params.put("base", TemplateExpander.AGENT_HOME);
        params.put("handoverMethod", method);
        params.put("handoverWaitMin", block.get("handoverWaitMin"));
        params.put("minBatteryPct", MIN_BATTERY_PCT);
        params.put("oddZone", zone);
        m.template = tplName + "@" + Docs.str(tpl, "metadata", "version");
        TemplateExpander.expand(m, tpl, params, null, Docs.num(Docs.get(cfg.zones().get(zone), "maxSpeedKph")));

        Map<String, String> unfit = new LinkedHashMap<>();
        for (String id : m.allowedAgents) {
            Agent a = cfg.agents().get(id);
            String why = FleetRegistry.unfit(a, FleetRegistry.need(m, m.tasks.getFirst()));
            if (why != null) unfit.put(id, why);
        }
        require(unfit.size() < m.allowedAgents.size(), "이 화물을 나를 수 있는 로봇이 없습니다: " + unfit);
        List<String> outside = new ArrayList<>();
        // 거점이 구역 밖인 것은 설정을 읽을 때 한 번 알린다
        if (q.pickup() != null && !inZones(cfg, m.serviceOdd, d.pickupX, d.pickupY)) outside.add("픽업지");
        if (!inZones(cfg, m.serviceOdd, d.destX, d.destY)) outside.add("수령지");
        if (!outside.isEmpty()) m.warning = String.join("와 ", outside) + "가 서비스 ODD 구역 밖에 있음";
        return m;
    }

    /** 시험용 무작위 요청. 거점에서 싣고, 서비스 구역이면서 되도록 ODD 구역인 곳으로 보낸다. */
    public Request random(ConfigSnapshot cfg, String serviceId) {
        Map<String, Object> svc = service(cfg, serviceId);
        Map<String, Object> block = Docs.map(svc, "robotDelivery");
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        Agent.Odd odd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        var r = ThreadLocalRandom.current();
        double x0 = area.stream().mapToDouble(p -> Docs.num(p.get("x"))).min().orElseThrow(), x1 = area.stream().mapToDouble(p -> Docs.num(p.get("x"))).max().orElseThrow();
        double y0 = area.stream().mapToDouble(p -> Docs.num(p.get("y"))).min().orElseThrow(), y1 = area.stream().mapToDouble(p -> Docs.num(p.get("y"))).max().orElseThrow();
        Point to = null;
        for (int i = 0; i < 1000; i++) {
            Point p = new Point(x0 + r.nextDouble() * (x1 - x0), y0 + r.nextDouble() * (y1 - y0));
            if (!Area.contains(area, p.x(), p.y())) continue;
            to = p;
            if (odd == null || inZones(cfg, odd, p.x(), p.y())) break;
        }
        double max = Math.min(10, Docs.num(block.get("maxWeightKg")));
        return new Request(serviceId, pick(ConfigSnapshot.strings(block.get("hubs"))), null, to, Math.max(0.1, Math.round(r.nextDouble() * max * 10) / 10.0),
                pick(ConfigSnapshot.strings(block.get("sizes"))), pick(temperatures(block)), pick(ConfigSnapshot.strings(block.get("handoverMethods"))), 60 + 10 * r.nextInt(7), false);
    }

    public static boolean inZones(ConfigSnapshot cfg, Agent.Odd odd, double x, double y) {
        return odd.zones().stream().anyMatch(z -> Area.contains(Docs.maps(cfg.zones().get(z), "area"), x, y));
    }

    public static List<String> temperatures(Map<String, Object> robotDelivery) {
        return robotDelivery.containsKey("temperatures") ? ConfigSnapshot.strings(robotDelivery.get("temperatures")) : List.of("ambient");
    }

    private static Map<String, Object> service(ConfigSnapshot cfg, String id) {
        Map<String, Object> svc = cfg == null || id == null ? null : cfg.services().get(id);
        require(svc != null && "robot-delivery".equals(svc.get("serviceType")), "배송로봇 서비스가 아닙니다: " + id);
        return svc;
    }

    private static <T> T pick(List<T> list) {
        return list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

    private static String number(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
