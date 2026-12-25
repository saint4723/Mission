package io.github.saint4723.mobilityops.web;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.Area;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.NoVehicle;
import io.github.saint4723.mobilityops.mission.Rejected;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 고객이 차량을 부르고 배송을 맡기는 화면의 API. 고객은 서비스 이름을 모르므로 출발지와 목적지로 맡을 서비스를 고른다.
 * 받은 요청은 관제 화면에서 넣은 것과 똑같이 다루고, 고객에게는 그 요청을 볼 열쇠(token)만 준다.
 */
@RestController
@RequestMapping("/api/request")
public class RequestController {
    private final PlatformService platform;
    /** 추천은 고르는 동안 여러 번 묻지만, 걷는 길을 구하느라 일이 많아 따로 막는다 */
    private static final int POINTS_PER_MINUTE = 60;
    private final RequestGuard guard;
    private final RequestGuard pointGuard = new RequestGuard(POINTS_PER_MINUTE);

    public RequestController(PlatformService platform, RequestGuard guard) {
        this.platform = platform;
        this.guard = guard;
    }

    public record Place(String name, double[] at) {}

    /** closed: 지금 요청을 받지 않는 이유. 받고 있으면 null */
    public record Service(String title, List<double[]> area, String closed) {}

    /** bookingMin: 몇 분 뒤까지 예약할 수 있는지. 0이면 예약을 받지 않는다. wheelchair: 휠체어로 탈 수 있는 차량이 있는지 */
    public record Calls(List<Service> services, int maxPassengers, int bookingMin, boolean wheelchair) {}

    /** 물품을 맡기고 찾을 수 있는 무인보관함 */
    public record Locker(String id, String name, double[] at) {}

    public record Deliveries(List<Service> services, List<Locker> lockers, double maxWeightKg, Set<String> sizes, Set<String> temperatures, Set<String> handoverMethods) {}

    /** 주문을 받는 가맹점. closed: 지금 받지 않는 이유 */
    public record Shop(String service, String id, String name, double[] at, String closed) {}

    /** services: 가맹점이 있는 배송로봇 서비스 */
    public record Orders(List<Service> services, List<Shop> shops, Set<String> handoverMethods) {}

    public record Info(Instant now, double speed, boolean paused, List<Place> places, Calls calls, Deliveries deliveries, Orders orders) {}

    @GetMapping
    public Info info() {
        return platform.read(() -> {
            ConfigSnapshot c = platform.config();
            List<Service> calls = new ArrayList<>(), deliveries = new ArrayList<>();
            Set<String> sizes = new LinkedHashSet<>(), temperatures = new LinkedHashSet<>(), methods = new LinkedHashSet<>();
            List<Service> selling = new ArrayList<>();
            List<Shop> shops = new ArrayList<>();
            Set<String> orderMethods = new LinkedHashSet<>();
            Map<String, Locker> lockers = new LinkedHashMap<>();
            int passengers = 0, booking = 0;
            double weight = 0;
            List<Map<String, Object>> all = c == null ? List.of() : List.copyOf(c.services().values());
            for (Map<String, Object> s : all) {
                if ("drt".equals(s.get("serviceType"))) {
                    calls.add(service(c, s));
                    passengers = Math.max(passengers, Docs.get(s, "drt", "maxPartySize") instanceof Number n ? n.intValue() : 99);
                    booking = Math.max(booking, Docs.get(s, "drt", "advanceBookingMin") instanceof Number n ? n.intValue() : 0);
                }
                Map<String, Object> b = deliveryBlock(s);
                if (b == null) continue;
                Service made = service(c, s);
                deliveries.add(made);
                Lockers.of(c, Docs.str(s, "metadata", "id")).stream().filter(l -> !Boolean.FALSE.equals(l.get("enabled"))).forEach(l -> lockers.put(Docs.str(l, "id"), new Locker(Docs.str(l, "id"), Docs.str(l, "name"), latLon(Docs.map(l, "location")))));
                List<PlatformService.Shop> own = platform.shops().stream().filter(x -> x.serviceId().equals(Docs.str(s, "metadata", "id"))).toList();
                if (!own.isEmpty()) {
                    selling.add(made);
                    orderMethods.addAll(ConfigSnapshot.strings(b.get("handoverMethods")));
                    own.forEach(x -> shops.add(new Shop(x.serviceId(), x.id(), x.name(), latLon(Map.of("x", x.x(), "y", x.y())), made.closed())));
                }
                weight = Math.max(weight, Docs.num(b.get("maxWeightKg")));
                sizes.addAll(ConfigSnapshot.strings(b.get("sizes")));
                temperatures.addAll(DeliveryPlanner.temperatures(b));
                methods.addAll(ConfigSnapshot.strings(b.get("handoverMethods")));
            }
            return new Info(platform.now(), platform.speed(), platform.paused(), c == null ? List.of() : places(c),
                    new Calls(calls, passengers, booking, c != null && c.agents().values().stream().anyMatch(a -> a.capabilities().contains(Mission.Assist.CAPABILITY))), new Deliveries(deliveries, List.copyOf(lockers.values()), weight, sizes, temperatures, methods), new Orders(selling, shops, orderMethods));
        });
    }

    private Service service(ConfigSnapshot c, Map<String, Object> s) {
        ZonedDateTime at = platform.now().atZone(RouteMissionPlanner.KST);
        String closed = platform.stoppedAt(Docs.str(s, "metadata", "id")) != null ? "지금은 운행을 멈춰 요청을 받지 않습니다" : ConfigSnapshot.closed(s, at);
        if (closed == null && c.assignedAgents(Docs.str(s, "metadata", "id"), at.toLocalDate(), at.toLocalTime()).isEmpty()) closed = "지금 배정된 차량이 없습니다";
        if (closed == null && platform.unlinked(Docs.str(s, "metadata", "id"))) closed = "지금은 연결된 차량이 없어 요청을 받지 않습니다";
        return new Service(String.valueOf(Docs.str(s, "metadata", "title")), Docs.maps(s, "area").stream().map(p -> latLon(p)).toList(), closed);
    }

    /** 이름으로 고를 수 있는 곳: 요청을 받는 구역 안의 거점, 정류장, 중계거점 */
    private static List<Place> places(ConfigSnapshot c) {
        Map<String, Map<String, Object>> at = new LinkedHashMap<>();
        c.routes().values().forEach(r -> Docs.maps(r, "stops").forEach(s -> at.putIfAbsent(Docs.str(s, "name"), Docs.map(s, "location"))));
        c.sites().values().forEach(s -> at.putIfAbsent(Docs.str(s, "name"), Docs.map(s, "location")));
        c.relayHubs().values().forEach(h -> at.putIfAbsent(Docs.str(h, "name"), Docs.map(h, "location")));
        List<Place> out = new ArrayList<>();
        at.forEach((name, loc) -> {
            boolean served = c.services().values().stream().filter(s -> "drt".equals(s.get("serviceType")) || deliveryBlock(s) != null)
                    .anyMatch(s -> Area.contains(Docs.maps(s, "area"), Docs.num(loc.get("x")), Docs.num(loc.get("y"))));
            if (name != null && served) out.add(new Place(name, latLon(loc)));
        });
        return out;
    }

    private static Map<String, Object> deliveryBlock(Map<String, Object> s) {
        return switch (String.valueOf(s.get("serviceType"))) {
            case "robot-delivery", "pbv-delivery" -> DeliveryPlanner.block(s);
            case "relay-delivery" -> Docs.map(s, "relayDelivery");
            default -> null;
        };
    }

    private static double[] latLon(Map<String, Object> loc) {
        GeoFrame.LatLon p = ConfigSnapshot.FRAME.latLonOf(loc);
        return new double[] {p.lat(), p.lon()};
    }

    /** 추천하는 승차점. walkM, walkMin: 고른 곳에서 걷는 거리(m)와 시간(분) */
    public record StopPoint(double[] at, String name, int walkM, int walkMin) {
        static StopPoint of(CallPlanner.StopPoint p) {
            GeoFrame.LatLon at = ConfigSnapshot.FRAME.toLatLon(p.at().x(), p.at().y());
            return new StopPoint(new double[] {at.lat(), at.lon()}, p.name(), p.walkM(), p.walkMin());
        }
    }

    /** 타거나 내리려는 곳에서 걸어갈 수 있는 승차점을 가까운 순서로 */
    @GetMapping("/points")
    public ResponseEntity<?> points(@RequestParam double lat, @RequestParam double lon, HttpServletRequest from) {
        if (!pointGuard.pass(from.getRemoteAddr(), System.nanoTime())) return tooMany();
        Point p = point(new ApiController.LatLon(lat, lon));
        ConfigSnapshot c = platform.read(platform::config);
        String id = c == null ? null : c.services().entrySet().stream().filter(s -> "drt".equals(s.getValue().get("serviceType")) && Area.contains(Docs.maps(s.getValue(), "area"), p.x(), p.y()))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        if (id == null) throw new IllegalArgumentException("차량을 부를 수 있는 구역 밖입니다");
        return ResponseEntity.ok(platform.stopPoints(id, p).stream().map(StopPoint::of).toList());
    }

    /** pickupTime: 예약할 때만 넣는 탑승 시각(한국 시각). hold: 보낼 차량이 없으면 날 때까지 기다림. guardian: 보호자에게 보여 줄 화면을 만듦 */
    public record CallRequest(ApiController.LatLon pickup, ApiController.LatLon dropoff, Integer passengers, LocalDateTime pickupTime, Boolean hold, Boolean guardian, Mission.Assist assist) {}

    @PostMapping(path = "/calls", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> call(@RequestBody CallRequest r, HttpServletRequest from) {
        if (!guard.pass(from.getRemoteAddr(), System.nanoTime())) return tooMany();
        if (r.pickup() == null) throw new IllegalArgumentException("타는 곳을 골라 주세요");
        if (r.dropoff() == null) throw new IllegalArgumentException("내리는 곳을 골라 주세요");
        Point a = point(r.pickup()), b = point(r.dropoff());
        return token(first(List.of("drt"), a, b, id -> platform.call(new CallPlanner.Request(id, a, b, r.passengers(), r.pickupTime(), false, r.assist()), Boolean.TRUE.equals(r.hold()), Boolean.TRUE.equals(r.guardian()))));
    }

    public record OrderRequest(String service, String store, String items, ApiController.LatLon destination, String toLocker, String handoverMethod) {}

    /** 가맹점에 주문한다 */
    @PostMapping(path = "/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> order(@RequestBody OrderRequest r, HttpServletRequest from) {
        if (!guard.pass(from.getRemoteAddr(), System.nanoTime())) return tooMany();
        if (r.destination() == null && blank(r.toLocker())) throw new IllegalArgumentException("받는 곳을 골라 주세요");
        return token(platform.order(new DeliveryPlanner.Order(r.service(), r.store(), r.items(), blank(r.toLocker()) ? point(r.destination()) : null, r.handoverMethod(), false, r.toLocker())));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** fromLocker, toLocker: 문 앞 대신 고른 무인보관함 */
    public record DeliveryRequest(ApiController.LatLon pickup, ApiController.LatLon destination, String fromLocker, String toLocker, Double weightKg, String size, String temperature, String handoverMethod, Integer deadlineMin) {}

    /** 로봇 한 대로 갈 수 있는 곳이면 배송로봇 서비스에, PBV 한 대로 갈 수 있으면 PBV 화물 서비스에, 아니면 연계 서비스에 맡긴다. */
    @PostMapping(path = "/deliveries", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> deliver(@RequestBody DeliveryRequest r, HttpServletRequest from) {
        if (!guard.pass(from.getRemoteAddr(), System.nanoTime())) return tooMany();
        boolean fromLocker = !blank(r.fromLocker()), toLocker = !blank(r.toLocker());
        if (!fromLocker && r.pickup() == null) throw new IllegalArgumentException("보내는 곳을 골라 주세요");
        if (!toLocker && r.destination() == null) throw new IllegalArgumentException("받는 곳을 골라 주세요");
        if (fromLocker || toLocker) return token(atLocker(r));
        Point a = point(r.pickup()), b = point(r.destination());
        return token(first(List.of("robot-delivery", "pbv-delivery", "relay-delivery"), a, b, id -> !"relay-delivery".equals(platform.config().services().get(id).get("serviceType"))
                ? platform.order(new DeliveryPlanner.Request(id, null, a, b, r.weightKg(), r.size(), r.temperature(), r.handoverMethod(), r.deadlineMin(), false))
                : platform.relay(new RelayPlanner.Request(id, a, b, r.weightKg(), r.size(), r.temperature(), r.handoverMethod(), r.deadlineMin(), null, false))));
    }

    /** 고른 보관함을 쓰는 배송로봇 서비스에 맡긴다. */
    private String atLocker(DeliveryRequest r) {
        List<String> chosen = Stream.of(r.fromLocker(), r.toLocker()).filter(x -> !blank(x)).toList();
        String id = platform.read(() -> platform.config() == null ? null : platform.config().services().keySet().stream()
                .filter(s -> Lockers.of(platform.config(), s).stream().map(l -> Docs.str(l, "id")).toList().containsAll(chosen)).findFirst().orElse(null));
        if (id == null) throw new IllegalArgumentException("고른 보관함을 함께 쓰는 서비스가 없습니다. 다른 보관함을 골라 주세요");
        return platform.order(new DeliveryPlanner.Request(id, null, blank(r.fromLocker()) ? point(r.pickup()) : null, blank(r.toLocker()) ? point(r.destination()) : null, r.weightKg(), r.size(), r.temperature(),
                r.handoverMethod(), r.deadlineMin(), false, r.fromLocker(), r.toLocker()));
    }

    /** 두 곳을 모두 맡는 서비스에 차례로 부탁해 처음 받아 준 임무의 id를 돌려준다. */
    private String first(List<String> types, Point a, Point b, Function<String, String> ask) {
        List<Map<String, Object>> able = platform.read(() -> platform.config() == null ? List.<Map<String, Object>>of()
                : types.stream().flatMap(t -> platform.config().services().values().stream().filter(s -> t.equals(s.get("serviceType"))))
                        .filter(s -> Area.contains(Docs.maps(s, "area"), a.x(), a.y()) && Area.contains(Docs.maps(s, "area"), b.x(), b.y())).toList());
        if (able.isEmpty()) throw new IllegalArgumentException("두 곳을 함께 맡는 서비스가 없습니다. 지도에 점선으로 그린 구역 한 곳 안에서 골라 주세요");
        Map<String, String> why = new LinkedHashMap<>();
        boolean later = false;
        for (Map<String, Object> s : able) {
            try {
                return ask.apply(Docs.str(s, "metadata", "id"));
            } catch (IllegalArgumentException e) {
                later |= e instanceof NoVehicle;
                why.put(Docs.str(s, "metadata", "title"), Rejected.forCustomer(e));
            }
        }
        Set<String> reasons = new LinkedHashSet<>(why.values());
        String all = reasons.size() == 1 ? reasons.iterator().next() : String.join("\n", why.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList());
        throw later ? new NoVehicle(all) : new IllegalArgumentException(all);
    }

    private ResponseEntity<Map<String, String>> token(String missionId) {
        return ResponseEntity.ok(Map.of("token", platform.read(() -> platform.missions().stream().filter(m -> m.id.equals(missionId)).map(m -> m.request().token).filter(Objects::nonNull).findFirst().orElseThrow())));
    }

    private static Point point(ApiController.LatLon p) {
        double[] xy = ConfigSnapshot.FRAME.toXY(p.lat(), p.lon());
        return new Point(xy[0], xy[1]);
    }

    private static ResponseEntity<Map<String, String>> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", "요청이 너무 잦습니다. 1분 뒤에 다시 해 주세요"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> bad(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()), "canHold", e instanceof NoVehicle);
    }
}
