package io.github.saint4723.mobilityops.mission;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.Area;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;

/**
 * 연계 배송 요청 한 건을 임무로 만든다. 환적 방식과 중계거점을 바꿔 가며 할 수 있는 임무를 모두 만들어 돌려주고,
 * 그 가운데 하나를 고르는 일은 차량의 지금 상태를 아는 쪽(PlatformService와 엔진)이 한다.
 */
@Component
public class RelayPlanner {
    /** 서비스 설정에 최소 배터리 항목이 없어 예시 주문(examples/)과 같은 값을 쓴다. 로봇이 처음부터 끝까지 가는 탑승 방식은 넉넉하게 */
    private static final int MIN_BATTERY_PCT = 30, MIN_BATTERY_BOARDING_PCT = 50;
    private static final int MAX_DEADLINE_MIN = 24 * 60;
    private static final List<String> SIZES = List.of("S", "M", "L");
    public static final Map<String, String> METHOD = Map.of("staffManual", "현장요원 수작업", "lockerVia", "무인보관함 경유", "robotBoarding", "로봇 탑승");

    /** 설정에 적힌 환적 방식 가운데 쓰는 것. 예전 파일에 남은 직접 환적(direct)은 더 쓰지 않으므로 뺀다 */
    public static List<String> methods(Object list) {
        return ConfigSnapshot.strings(list).stream().filter(METHOD::containsKey).toList();
    }

    /** 화면에 보일 이름. 지난 임무에는 더 쓰지 않는 방식도 있다 */
    public static String label(String method) {
        return METHOD.getOrDefault(method, "직접 환적");
    }

    /**
     * @param method      환적 방식. null이면 서비스가 허용하는 방식을 모두 따져 본다
     * @param noRecipient 수령인이 나타나지 않는 상황을 시험한다 (시뮬레이션)
     */
    public record Request(String serviceId, Point pickup, Point destination, Double weightKg, String size, String temperature,
                          String handoverMethod, Integer deadlineMin, String method, boolean noRecipient) {}

    /** 만들 수 있는 임무와, 만들지 못한 방식의 이유 */
    public record Options(List<Mission> missions, Set<String> reasons) {}

    public Options plan(ConfigSnapshot cfg, Request q, Instant now, int run, int no, Lockers.Ledger cells) {
        Map<String, Object> svc = service(cfg, q.serviceId());
        Map<String, Object> block = Docs.map(svc, "relayDelivery");
        var local = now.atZone(RouteMissionPlanner.KST);
        String closed = ConfigSnapshot.closed(svc, local);
        require(closed == null, closed);
        require(q.weightKg() != null && q.weightKg() > 0, "무게를 넣어 주세요");
        double max = Docs.num(block.get("maxWeightKg"));
        require(q.weightKg() <= max, "무게는 " + DeliveryPlanner.number(max) + "kg까지 받습니다");
        String temperature = q.temperature() == null ? "ambient" : q.temperature();
        require(ConfigSnapshot.strings(block.get("sizes")).contains(q.size()), "이 서비스가 받지 않는 크기입니다: " + q.size());
        require(DeliveryPlanner.temperatures(block).contains(temperature), "이 서비스가 받지 않는 온도 조건입니다: " + temperature);
        List<String> handovers = ConfigSnapshot.strings(block.get("handoverMethods"));
        String handover = q.handoverMethod() == null ? handovers.getFirst() : q.handoverMethod();
        require(handovers.contains(handover), "이 서비스가 쓰지 않는 인증 방식입니다: " + handover);
        require(q.deadlineMin() != null && q.deadlineMin() > 0 && q.deadlineMin() <= MAX_DEADLINE_MIN, "기한은 1분에서 " + MAX_DEADLINE_MIN + "분 사이로 넣어 주세요");
        require(q.pickup() != null, "픽업지를 골라 주세요");
        require(q.destination() != null, "수령지를 골라 주세요");
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        require(Area.contains(area, q.pickup().x(), q.pickup().y()), "픽업지가 서비스 구역 밖입니다");
        require(Area.contains(area, q.destination().x(), q.destination().y()), "수령지가 서비스 구역 밖입니다");
        List<String> methods = methods(block.get("transferMethods"));
        if (q.method() != null) {
            require(methods.contains(q.method()), "이 서비스가 쓰지 않는 환적 방식입니다: " + METHOD.getOrDefault(q.method(), q.method()));
            methods = List.of(q.method());
        }
        Agent.Odd odd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
        require(odd != null, "서비스에 ODD 구역이 없어 요청을 받을 수 없습니다");
        List<String> agents = cfg.assignedAgents(q.serviceId(), local.toLocalDate(), local.toLocalTime());
        require(!agents.isEmpty(), "지금 이 서비스에 배정된 차량이 없습니다");

        List<Map<String, Object>> hubs = new ArrayList<>();
        Set<String> reasons = new LinkedHashSet<>();
        for (String id : ConfigSnapshot.strings(block.get("relayHubs"))) {
            Map<String, Object> h = cfg.relayHubs().get(id);
            String why = unusable(h, q.size(), odd, now);
            if (why == null) hubs.add(h);
            else reasons.add(Docs.str(h, "name") + ": " + why);
        }
        List<Mission> out = new ArrayList<>();
        for (String method : methods) {
            Map<String, Object> tpl = cfg.relayTemplate(method);
            if (tpl == null) {
                reasons.add(METHOD.get(method) + " 템플릿이 없음");
                continue;
            }
            List<String> hubInputs = Docs.map(tpl, "inputs").keySet().stream().filter(k -> "relayHubRef".equals(Docs.str(tpl, "inputs", k, "type"))).toList();
            int before = out.size();
            for (Way way : ways(cfg, block, method, routes(tpl, method, hubInputs, hubs, 0, new LinkedHashMap<>()))) {
                Map<String, Map<String, Object>> route = way.hubs();
                List<String> trunks = way.trunks();
                boolean byRun = trunks != null;
                Mission.Cell cell = null;
                if (Docs.map(tpl, "inputs").values().stream().anyMatch(i -> i instanceof Map<?, ?> m && "lockerRef".equals(m.get("type")))) {
                    cell = cell(cfg, route.values().iterator().next(), q.size(), temperature, cells, now);
                    if (cell == null) {
                        reasons.add(Docs.str(route.values().iterator().next(), "name") + "에 빈 보관함 칸이 없음");
                        continue;
                    }
                }
                Mission m = new Mission();
                m.run = run;
                m.id = "R" + run + "-" + q.serviceId() + "-L" + no;
                m.serviceId = q.serviceId();
                m.title = "연계 배송 " + no + "번";
                m.startAt = now;
                m.allowedAgents = new ArrayList<>(agents);
                // 구역은 태스크마다 따로 확인한다. 도로는 PBV가, 보도는 로봇이 다닌다
                m.serviceOdd = new Agent.Odd(List.of(), odd.timeOfDay(), odd.weather(), odd.maxSpeedKph());
                m.delivery = delivery(q, temperature, handover, now, no);
                m.delivery.priority = DeliveryPlanner.priority(block);
                fill(cfg, m, tpl, method, route, cell, block);
                if (byRun) byRun(m, trunks);
                if (!DeliveryPlanner.inZones(cfg, odd, q.pickup().x(), q.pickup().y())) m.warning = "픽업지가 서비스 ODD 구역 밖에 있음";
                else if (!DeliveryPlanner.inZones(cfg, odd, q.destination().x(), q.destination().y())) m.warning = "수령지가 서비스 ODD 구역 밖에 있음";
                out.add(m);
            }
            if (out.size() == before) reasons.add(METHOD.get(method) + ": 쓸 수 있는 중계거점이 모자람");
        }
        return new Options(out, reasons);
    }

    /** 지나는 중계거점들. trunks는 간선으로 쓸 수 있는 노선 서비스이고, 이 임무에 PBV를 배차하면 null */
    private record Way(Map<String, Map<String, Object>> hubs, List<String> trunks) {}

    /** 중계거점들마다, PBV를 배차하는 길과 두 거점에 서는 노선 운행편을 쓰는 길 */
    private static List<Way> ways(ConfigSnapshot cfg, Map<String, Object> block, String method, List<Map<String, Map<String, Object>>> routes) {
        List<Way> out = new ArrayList<>();
        for (var route : routes) {
            out.add(new Way(route, null));
            List<String> stops = route.values().stream().map(h -> Docs.str(h, "stop")).toList();
            // 화물을 사람이 옮기면 운행편이 오기까지, 받아 갈 로봇이 오기까지 거점에 보관해야 한다
            if (stops.contains(null) || !"robotBoarding".equals(method) && route.values().stream().anyMatch(h -> !Boolean.TRUE.equals(h.get("storage")))) continue;
            List<String> trunks = ConfigSnapshot.strings(block.get("trunkRoutes")).stream().filter(id -> {
                Map<String, Object> b = Docs.map(cfg.services().get(id), "pbvRoute");
                return stopsOf(cfg.routes().get(Docs.str(b, "route"))).containsAll(stops) && (!"robotBoarding".equals(method) || Boolean.TRUE.equals(b.get("robotBoarding")));
            }).toList();
            if (!trunks.isEmpty()) out.add(new Way(route, trunks));
        }
        return out;
    }

    public static Set<String> stopsOf(Map<String, Object> route) {
        Set<String> out = new LinkedHashSet<>();
        for (String k : List.of("stops", "returnStops")) if (route.containsKey(k)) Docs.maps(route, k).forEach(s -> out.add(Docs.str(s, "id")));
        return out;
    }

    /** PBV의 일 가운데 싣는 것과 내리는 것만 남겨 노선 운행편에 맡긴다. */
    private static void byRun(Mission m, List<String> services) {
        m.relay.ride = new Mission.Ride();
        m.relay.ride.services.addAll(services);
        int slot = m.tasks.stream().filter(t -> t.bay != null).findFirst().orElseThrow().slot;
        List<Mission.Task> cargo = m.slot(slot).stream().filter(t -> t.steps.stream().anyMatch(s -> s.type().handlesCargo())).toList();
        Mission.Task load = cargo.getFirst(), unload = cargo.getLast();
        List<String> gone = m.slot(slot).stream().filter(t -> !cargo.contains(t)).map(t -> t.id).toList();
        for (Mission.Task t : m.tasks) {
            t.after.removeAll(gone);
            if (gone.contains(t.arriveWith)) t.arriveWith = t.arriveWith.startsWith("trunk-approach") ? load.id : unload.id;
        }
        m.tasks.removeIf(t -> gone.contains(t.id));
        unload.after = new ArrayList<>(List.of(load.id));
        load.sameAgentAs = null;
        unload.sameAgentAs = load.id;
        for (Mission.Task t : cargo) {
            t.ride = true;
            t.steps = new ArrayList<>();
            t.bay = t.hub = null;
            t.syncWith.clear();
            Mission.Contact c = m.contacts.get("hub-" + t.id);
            if (c != null) c.code = null; // 정차할 때 열려 있는 적재함이라 확인할 코드가 없다
        }
    }

    /** 이미 받은 임무의 중계거점만 바꾼 것 */
    public record Detours(Mission base, List<Mission> others) {}

    /**
     * 같은 환적 방식으로 다른 중계거점을 지나는 임무를 모두 만든다. base는 지금 거점으로 다시 펼친 것으로, 무엇이 달라지는지 견줄 때 쓴다.
     * 설정이 바뀌어 견줄 수 없으면 null
     */
    public Detours detours(ConfigSnapshot cfg, Mission m, Instant now, Lockers.Ledger cells) {
        Map<String, Object> svc = cfg.services().get(m.serviceId);
        Map<String, Object> tpl = cfg.relayTemplate(m.relay.method);
        Agent.Odd odd = svc == null ? null : ConfigSnapshot.odd(Docs.map(svc, "odd"));
        if (odd == null || tpl == null || !m.template.equals(Docs.str(tpl, "metadata", "name") + "@" + Docs.str(tpl, "metadata", "version"))) return null;
        Map<String, Object> block = Docs.map(svc, "relayDelivery");
        List<Map<String, Object>> passing = new ArrayList<>();
        for (Mission.HubStop h : m.relay.hubs) passing.add(cfg.relayHubs().get(h.id()));
        Mission.Cell own = m.relay.cell;
        if (passing.contains(null) || (own == null) != (m.relay.locker == null)) return null;
        List<String> inputs = Docs.map(tpl, "inputs").keySet().stream().filter(k -> "relayHubRef".equals(Docs.str(tpl, "inputs", k, "type"))).toList();
        Map<String, Map<String, Object>> current = new LinkedHashMap<>();
        for (int i = 0; i < inputs.size(); i++) current.put(inputs.get(i), passing.get(i));
        Mission base = again(cfg, m, tpl, current, own, block);
        // 지금 지나는 거점은 그대로 둘 수 있게 넣는다
        List<Map<String, Object>> hubs = ConfigSnapshot.strings(block.get("relayHubs")).stream().map(cfg.relayHubs()::get)
                .filter(h -> passing.contains(h) || unusable(h, m.delivery.size, odd, now) == null).toList();
        List<Mission> out = new ArrayList<>();
        for (Map<String, Map<String, Object>> route : routes(tpl, m.relay.method, inputs, hubs, 0, new LinkedHashMap<>())) {
            if (route.equals(current)) continue;
            Map<String, Object> first = route.values().iterator().next();
            Mission.Cell cell = own == null || first.equals(passing.getFirst()) ? own : cell(cfg, first, m.delivery.size, m.delivery.temperature, cells, now);
            if (own == null || cell != null) out.add(again(cfg, m, tpl, route, cell, block));
        }
        return new Detours(base, out);
    }

    private static Mission again(ConfigSnapshot cfg, Mission m, Map<String, Object> tpl, Map<String, Map<String, Object>> route, Mission.Cell cell, Map<String, Object> block) {
        Mission n = new Mission();
        n.id = m.id;
        n.serviceId = m.serviceId;
        n.allowedAgents = m.allowedAgents;
        n.serviceOdd = m.serviceOdd;
        n.delivery = m.delivery;
        fill(cfg, n, tpl, m.relay.method, route, cell, block);
        return n;
    }

    private static Mission.Delivery delivery(Request q, String temperature, String handover, Instant now, int no) {
        Mission.Delivery d = new Mission.Delivery();
        d.no = no;
        d.requestedAt = now;
        d.pickupName = "픽업지";
        d.pickupX = q.pickup().x();
        d.pickupY = q.pickup().y();
        d.destX = q.destination().x();
        d.destY = q.destination().y();
        d.weightKg = q.weightKg();
        d.size = q.size();
        d.temperature = temperature;
        d.handoverMethod = handover;
        d.deadline = now.plus(Duration.ofMinutes(q.deadlineMin()));
        d.simNoRecipient = q.noRecipient();
        return d;
    }

    private static void fill(ConfigSnapshot cfg, Mission m, Map<String, Object> tpl, String method, Map<String, Map<String, Object>> route, Mission.Cell cell,
                             Map<String, Object> block) {
        Mission.Delivery d = m.delivery;
        m.relay = new Mission.Relay();
        m.relay.method = method;
        route.values().forEach(h -> m.relay.hubs.add(new Mission.HubStop(Docs.str(h, "id"), Docs.str(h, "name"), Docs.num(Docs.get(h, "location", "x")), Docs.num(Docs.get(h, "location", "y")))));
        Map<String, Object> hub = route.values().iterator().next();
        Map<String, Object> params = new LinkedHashMap<>(route);
        if (cell != null) {
            m.relay.cell = cell;
            m.relay.locker = cell.name;
            Docs.map(tpl, "inputs").forEach((k, v) -> {
                if ("lockerRef".equals(Docs.str(tpl, "inputs", k, "type"))) params.put(k, Map.of("name", cell.name, "location", Map.of("x", cell.x, "y", cell.y), "id", Docs.str(hub, "id")));
            });
        }
        params.put("pickup", Map.of("x", d.pickupX, "y", d.pickupY, "name", d.pickupName));
        params.put("destination", Map.of("x", d.destX, "y", d.destY, "name", "수령지"));
        params.put("parcel", Map.of("weightKg", d.weightKg, "size", d.size, "temperature", d.temperature));
        params.put("deadline", d.deadline);
        params.put("handoverMethod", d.handoverMethod);
        if (block.containsKey("handoverWaitMin")) params.put("handoverWaitMin", block.get("handoverWaitMin"));
        params.put("minBatteryPct", "robotBoarding".equals(method) ? MIN_BATTERY_BOARDING_PCT : MIN_BATTERY_PCT);
        params.put("oddZone", hub.get("sidewalkZone"));
        params.put("roadZone", hub.get("roadZone"));
        m.template = Docs.str(tpl, "metadata", "name") + "@" + Docs.str(tpl, "metadata", "version");
        Map<String, Double> kph = new HashMap<>();
        cfg.zones().forEach((id, z) -> kph.put(id, Docs.num(z.get("maxSpeedKph"))));
        TemplateExpander.expand(m, tpl, params, kph);
    }

    /** 지금 이 거점에서 옮길 수 없는 이유. 쓸 수 있으면 null */
    private static String unusable(Map<String, Object> h, String size, Agent.Odd odd, Instant now) {
        if (Boolean.FALSE.equals(h.get("enabled"))) return "임시 폐쇄 중";
        if (h.containsKey("maxParcelSize") && SIZES.indexOf(size) > SIZES.indexOf(Docs.str(h, "maxParcelSize"))) return "크기 " + size + "를 옮길 수 없음";
        if (!ConfigSnapshot.within(ConfigSnapshot.strings(h.get("operatingHours")), now)) return "거점 운영 시간이 아님";
        if (!odd.zones().contains(Docs.str(h, "roadZone")) || !odd.zones().contains(Docs.str(h, "sidewalkZone"))) return "거점의 구역이 서비스 ODD에 없음";
        return null;
    }

    /** 템플릿의 거점 입력마다 서로 다른 거점을 넣은 모든 조합. PBV와 로봇은 한 구역 안에서만 다니므로 거점들의 구역이 같아야 한다 */
    private static List<Map<String, Map<String, Object>>> routes(Map<String, Object> tpl, String method, List<String> inputs, List<Map<String, Object>> hubs, int i,
                                                                  Map<String, Map<String, Object>> picked) {
        if (i == inputs.size()) return List.of(new LinkedHashMap<>(picked));
        String own = Docs.str(tpl, "inputs", inputs.get(i), "transferMethod");
        List<Map<String, Map<String, Object>>> out = new ArrayList<>();
        for (Map<String, Object> h : hubs) {
            if (!ConfigSnapshot.strings(h.get("methods")).contains(own == null ? method : own) || picked.containsValue(h)) continue;
            if (picked.values().stream().anyMatch(p -> !Objects.equals(p.get("roadZone"), h.get("roadZone")) || !Objects.equals(p.get("sidewalkZone"), h.get("sidewalkZone")))) continue;
            picked.put(inputs.get(i), h);
            out.addAll(routes(tpl, method, inputs, hubs, i + 1, picked));
            picked.remove(inputs.get(i));
        }
        return out;
    }

    /** 거점의 보관함에서 잡은, 이 화물을 넣을 빈 칸. 없으면 null */
    private static Mission.Cell cell(ConfigSnapshot cfg, Map<String, Object> hub, String size, String temperature, Lockers.Ledger cells, Instant now) {
        return ConfigSnapshot.strings(hub.get("lockers")).stream().map(cfg.lockers()::get).map(l -> Lockers.assign(l, size, temperature, cells, now)).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** 시험용 무작위 요청. 한 거점 가까이에서 싣고 다른 거점 가까이로 보낸다. */
    public Request random(ConfigSnapshot cfg, String serviceId) {
        Map<String, Object> svc = service(cfg, serviceId);
        Map<String, Object> block = Docs.map(svc, "relayDelivery");
        List<Map<String, Object>> hubs = new ArrayList<>(ConfigSnapshot.strings(block.get("relayHubs")).stream().map(cfg.relayHubs()::get).toList());
        var r = ThreadLocalRandom.current();
        Map<String, Object> from = hubs.get(r.nextInt(hubs.size()));
        Map<String, Object> to = hubs.stream().filter(h -> h != from).min(Comparator.comparingInt(h -> r.nextInt())).orElse(from);
        List<Map<String, Object>> area = Docs.maps(svc, "area");
        double max = Math.min(10, Docs.num(block.get("maxWeightKg")));
        return new Request(serviceId, near(from, area), near(to, area), Math.max(0.1, Math.round(r.nextDouble() * max * 10) / 10.0), DeliveryPlanner.pick(ConfigSnapshot.strings(block.get("sizes"))),
                DeliveryPlanner.pick(DeliveryPlanner.temperatures(block)), DeliveryPlanner.pick(ConfigSnapshot.strings(block.get("handoverMethods"))), 90 + 10 * r.nextInt(7), null, false);
    }

    private static Point near(Map<String, Object> hub, List<Map<String, Object>> area) {
        var r = ThreadLocalRandom.current();
        double x = Docs.num(Docs.get(hub, "location", "x")), y = Docs.num(Docs.get(hub, "location", "y"));
        for (int i = 0; i < 100; i++) {
            Point p = new Point(x + r.nextDouble(-300, 300), y + r.nextDouble(-300, 300));
            if (Area.contains(area, p.x(), p.y())) return p;
        }
        return new Point(x, y);
    }

    private static Map<String, Object> service(ConfigSnapshot cfg, String id) {
        Map<String, Object> svc = cfg == null || id == null ? null : cfg.services().get(id);
        require(svc != null && "relay-delivery".equals(svc.get("serviceType")), "연계 배송 서비스가 아닙니다: " + id);
        return svc;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
