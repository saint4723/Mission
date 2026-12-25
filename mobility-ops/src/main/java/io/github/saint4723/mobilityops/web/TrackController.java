package io.github.saint4723.mobilityops.web;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.mission.TemplateExpander;

/** 고객이 자기 요청 하나만 보는 화면의 API. 짐작할 수 없는 열쇠(token)를 아는 사람만 볼 수 있고, 할 수 있는 일은 취소와, 가고 있거나 다 옮겼다고 알리는 것뿐이다. 받는 사람은 따로 받은 열쇠로 자기 코드만 본다. */
@RestController
public class TrackController {
    private final PlatformService platform;
    private final FleetRegistry fleet;
    private final EventLog events;

    public TrackController(PlatformService platform, FleetRegistry fleet, EventLog events) {
        this.platform = platform;
        this.fleet = fleet;
        this.events = events;
    }

    public record Message(Instant at, String text) {}

    /** cancellable: 고객이 지금 취소할 수 있는지. due: 배송은 기한, 호출은 탑승 예정 시각. eta: 도착 예상. vehicle: 이 요청을 맡아 움직이는 차량이 있을 때만.
     *  changes: 지금 바꿀 수 있는 것 (destination, pickup, via). lockers: 바꿀 때 고를 수 있는 빈 칸이 있는 무인보관함, 받는 곳에서 가까운 순서. guardian: 승객이 보호자에게 줄 화면의 열쇠, 정하지 않았으면 null. choices: 고장 난 차량의 승객이 지금 고를 수 있는 것. codes: 이 사람이 차량에서 쓸 코드. recipient: 받는 사람에게 따로 줄 화면의 열쇠, 받는 사람이 보는 중이거나 배송이 아니면 null */
    public record Track(String title, boolean call, String status, boolean done, boolean cancellable, Instant now, Instant due, Instant eta, String vehicle, double[] vehicleAt, double[] pickup,
                        double[] destination, List<Message> messages, List<Code> codes, String recipient, List<Mission.Choice> choices, List<String> changes, boolean riding, List<Order> orders, List<Shop> shops, List<Lockers.Offer> lockers, String guardian) {}

    /** 가게에 낸 주문. moved: 따로 배달로 바뀐 주문의 고객 화면 열쇠. cancellable: 이 주문만 취소할 수 있는지 */
    public record Order(int no, String store, String items, Mission.StoreOrder.OrderState state, boolean loaded, String moved, boolean cancellable) {}

    /** 이 배달에 함께 받을 수 있는 가게 */
    public record Shop(String id, String name) {}

    /** key: 접점의 이름. qr: QR코드이면 true, 숫자이면 false. canDeclare: 문이 열려 있어 다 옮겼다고 알릴 수 있는지.
     *  waitUntil: 차량이 이때까지 기다림, 기다리는 중이 아니면 null. canCome: 가고 있다고 답할 수 있는지. canOpen: 코드 없이 이 화면에서 문을 열 수 있는지 */
    public record Code(String key, String title, boolean qr, String code, boolean canDeclare, String declare, Instant waitUntil, boolean canCome, boolean canOpen) {}

    @GetMapping("/api/track/{token}")
    public ResponseEntity<Track> track(@PathVariable String token) {
        Track t = platform.read(() -> platform.missions().stream().filter(m -> m.request() != null && (token.equals(m.request().token) || forRecipient(m, token))).findFirst().map(m -> view(m, forRecipient(m, token))).orElse(null));
        return t == null ? ResponseEntity.notFound().build() : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(t);
    }

    @PostMapping(path = "/api/track/{token}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> cancel(@PathVariable String token, @RequestBody Map<String, Object> ignored) {
        String id = platform.read(() -> platform.missions().stream().filter(m -> m.request() != null && token.equals(m.request().token)).map(m -> m.id).findFirst().orElse(null));
        if (id == null) return ResponseEntity.notFound().build();
        try {
            platform.cancelByCustomer(id);
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) { // 누르는 사이에 화물을 실었거나 이미 끝남
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** contact: 답하는 접점의 이름 */
    public record Declaration(String contact) {}

    @PostMapping(path = "/api/track/{token}/declare", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> declare(@PathVariable String token, @RequestBody Declaration d) {
        return answer(token, d, platform::declareByCustomer);
    }

    /** 차량이 기다리는 곳으로 가고 있다고 답한다 */
    @PostMapping(path = "/api/track/{token}/coming", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> coming(@PathVariable String token, @RequestBody Declaration d) {
        return answer(token, d, platform::comingByCustomer);
    }

    private ResponseEntity<Map<String, String>> answer(String token, Declaration d, BiConsumer<String, String> what) {
        String id = platform.read(() -> platform.missions().stream().filter(m -> m.request() != null && (token.equals(m.request().token) || forRecipient(m, token)))
                .filter(m -> codes(m, forRecipient(m, token)).stream().anyMatch(c -> c.key().equals(d.contact()))).map(m -> m.id).findFirst().orElse(null));
        if (id == null) return ResponseEntity.notFound().build();
        try {
            what.accept(id, d.contact());
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** 경유지에서 문을 연다 */
    @PostMapping(path = "/api/track/{token}/open", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> open(@PathVariable String token, @RequestBody Declaration d) {
        return answer(token, d, platform::openByCustomer);
    }

    /** 부른 차량의 타거나 내릴 곳을 바꿀 때 고를 수 있는 승차점 */
    @GetMapping("/api/track/{token}/points")
    public ResponseEntity<?> points(@PathVariable String token, @RequestParam double lat, @RequestParam double lon) {
        String service = platform.read(() -> platform.missions().stream().filter(m -> m.call != null && !m.state.isFinal() && token.equals(m.request().token)).map(m -> m.serviceId).findFirst().orElse(null));
        if (service == null) return ResponseEntity.notFound().build();
        double[] xy = ConfigSnapshot.FRAME.toXY(lat, lon);
        try {
            return ResponseEntity.ok(CallPlanner.recommend(platform.read(platform::config), service, new DeliveryPlanner.Point(xy[0], xy[1])).stream().map(RequestController.StopPoint::of).toList());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** what: destination, pickup, via. locker: 자리 대신 고른 무인보관함 */
    public record Change(String what, Double lat, Double lon, String locker) {}

    /** 내릴 곳이나 받는 곳, 탈 곳을 바꾸거나 경유지를 더한다. 받는 사람은 받는 곳만 바꿀 수 있다 */
    @PostMapping(path = "/api/track/{token}/change", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> change(@PathVariable String token, @RequestBody Change q) {
        boolean box = q.locker() != null;
        String id = q.what() == null || !box && (q.lat() == null || q.lon() == null) ? null : platform.read(() -> platform.missions().stream().filter(m -> m.request() != null && (token.equals(m.request().token) || forRecipient(m, token) && "destination".equals(q.what()))).map(m -> m.id).findFirst().orElse(null));
        if (id == null) return ResponseEntity.notFound().build();
        double[] xy = box ? null : ConfigSnapshot.FRAME.toXY(q.lat(), q.lon());
        try {
            platform.change(id, q.what(), box ? null : new DeliveryPlanner.Point(xy[0], xy[1]), q.locker(), false);
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** 승객이 정한 보호자가 보는 것. 코드도, 할 수 있는 일도 없다. vehicleAt: 차량이 알려 온 위치. 운행이 끝나면 보이지 않는다 */
    public record Guardian(String title, String status, boolean done, Instant eta, boolean riding, String vehicle, double[] vehicleAt, double[] pickup, double[] destination, List<Mission.Notice> messages) {}

    @GetMapping("/api/guardian/{token}")
    public ResponseEntity<Guardian> guardian(@PathVariable String token) {
        Guardian g = platform.read(() -> platform.missions().stream().filter(m -> m.call != null && token.equals(m.call.guardianToken)).findFirst().map(m -> {
            Track t = view(m, false);
            return new Guardian(t.title(), t.status(), t.done(), t.eta(), t.riding(), t.vehicle(), t.vehicleAt(), t.done() ? null : t.pickup(), t.done() ? null : t.destination(), List.copyOf(m.call.guardianNotices));
        }).orElse(null));
        return g == null ? ResponseEntity.notFound().build() : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(g);
    }

    /** 승객이 보호자에게 그만 보여 준다 */
    @PostMapping(path = "/api/track/{token}/unshare", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> unshare(@PathVariable String token, @RequestBody Map<String, Object> ignored) {
        String id = platform.read(() -> platform.missions().stream().filter(m -> m.call != null && token.equals(m.call.token)).map(m -> m.id).findFirst().orElse(null));
        if (id == null) return ResponseEntity.notFound().build();
        try {
            platform.stopSharing(id);
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private static List<Mission.Choice> choices(Mission m) {
        if (m.call == null || !m.call.stranded || m.state.isFinal() || m.call.choice == Mission.Choice.REASSIGN) return List.of();
        return Stream.of(Mission.Choice.values()).filter(c -> c != m.call.choice).toList();
    }

    public record Chosen(Mission.Choice choice) {}

    /** 고장 난 차량의 승객이 기다릴지, 갈아탈지, 내릴지 고른다 */
    @PostMapping(path = "/api/track/{token}/choose", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> choose(@PathVariable String token, @RequestBody Chosen q) {
        String id = q.choice() == null ? null : platform.read(() -> platform.missions().stream().filter(m -> m.call != null && token.equals(m.call.token)).map(m -> m.id).findFirst().orElse(null));
        if (id == null) return ResponseEntity.notFound().build();
        try {
            platform.chooseByPassenger(id, q.choice());
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private static boolean forRecipient(Mission m, String token) {
        return m.delivery != null && token.equals(m.delivery.recipientToken);
    }

    /** 아직 쓸 일이 남은 코드만 보여 준다. 받는 사람에게는 받을 때 쓸 코드만 보인다. */
    private static List<Code> codes(Mission m, boolean recipient) {
        if (m.state.isFinal()) return List.of();
        List<Code> out = new ArrayList<>();
        m.contacts.forEach((key, c) -> {
            boolean mine = key.equals(TemplateExpander.DESTINATION) || key.equals(Lockers.COLLECT);
            if ("app".equals(c.method) && c.phase == Mission.Contact.Phase.WAITING || c.staff || recipient && !mine || c.phase.compareTo(Mission.Contact.Phase.CONFIRMED) >= 0 || !key.equals(TemplateExpander.RETURN) && !key.equals(Lockers.TAKE_BACK) && m.delivery != null && m.delivery.returning || m.call != null && key.equals(TemplateExpander.ALIGHTING) && !m.call.onboard) return;
            String[] text = switch (key) {
                case TemplateExpander.PICKUP -> new String[] {"화물을 실을 때", "다 실었습니다"};
                case TemplateExpander.DESTINATION -> new String[] {"화물을 받을 때", "다 꺼냈습니다"};
                case TemplateExpander.RETURN -> new String[] {"돌아온 화물을 받을 때", "다 꺼냈습니다"};
                case Lockers.DEPOSIT -> new String[] {m.delivery.from.place() + "에 넣을 때", "다 넣었습니다"};
                case Lockers.COLLECT -> new String[] {m.delivery.to.place() + "에서 꺼낼 때 (" + until(m.delivery.to.keepUntil) + "까지)", "다 꺼냈습니다"};
                case Lockers.TAKE_BACK -> new String[] {m.delivery.stored() == null ? "되찾을 때" : m.delivery.stored().place() + "에서 되찾을 때 (" + until(m.delivery.stored().keepUntil) + "까지)", "다 꺼냈습니다"};
                case TemplateExpander.BOARDING -> new String[] {"탈 때", "모두 탔습니다"};
                case TemplateExpander.ALIGHTING -> new String[] {"내릴 때", "모두 내렸습니다"};
                case String s when s.startsWith(TemplateExpander.VIA) -> new String[] {"경유지에서", "다 타고 내렸습니다"};
                default -> new String[] {c.who, "마쳤습니다"};
            };
            out.add(new Code(key, text[0], "qr".equals(c.method), c.code, c.phase == Mission.Contact.Phase.OPEN, text[1], c.phase == Mission.Contact.Phase.ARRIVED ? c.waitUntil : null, c.phase == Mission.Contact.Phase.ARRIVED && c.comingAt == null && !"app".equals(c.method), "app".equals(c.method) && c.phase == Mission.Contact.Phase.ARRIVED && !c.approved));
        });
        return out;
    }

    private static String until(Instant t) {
        return DateTimeFormatter.ofPattern("M월 d일 HH:mm").format(t.atZone(RouteMissionPlanner.KST));
    }

    private Track view(Mission m, boolean recipient) {
        Mission.Request r = m.request();
        boolean done = m.state.isFinal() || r.result != null;
        Mission.Task now = done ? null : m.tasks.stream().filter(t -> t.agentId != null && (t.state == Mission.TaskState.RUNNING || t.state == Mission.TaskState.ASSIGNED)).reduce((a, b) -> b).orElse(null);
        if (now == null && !done && m.delivery != null && m.delivery.pbv) now = m.tasks.stream().filter(t -> t.agentId != null && !t.state.isFinal()).findFirst().orElse(null); // 다른 배송의 곳에 먼저 들르는 중
        String on = done ? null : carrier(m);
        VehicleState v = on != null ? fleet.state(on) : now == null ? null : fleet.state(now.agentId);
        boolean known = m.tasks.getFirst().agentId != null; // 맡을 차량이 정해지기 전의 예상은 믿을 수 없다
        return new Track(m.title, m.call != null, status(m), done, !recipient && MissionEngine.customerCanCancel(m), platform.now(), r.deadline, done || !known ? null : platform.eta(m), v == null ? null : v.agentId(),
                v == null ? null : latLon(v.x(), v.y()), latLon(r.pickupX, r.pickupY), latLon(r.destX, r.destY),
                events.notices(m.id).stream().map(e -> new Message(e.at(), e.message().substring(e.message().indexOf(": ") + 2))).toList(), codes(m, recipient),
                recipient || m.delivery == null || done ? null : m.delivery.recipientToken, choices(m), Stream.of("destination", "pickup", "via").filter(w -> (!recipient || w.equals("destination")) && MissionEngine.canChange(m, w)).toList(), m.call != null && m.call.onboard, recipient ? List.of() : orders(m),
                recipient || !MissionEngine.canJoin(m) ? List.of() : platform.shops().stream().filter(s -> s.serviceId().equals(m.serviceId)).map(s -> new Shop(s.id(), s.name())).toList(), lockers(m), m.call == null || done ? null : m.call.guardianToken);
    }

    /** 화물이나 화물을 실은 로봇을 싣고 있는 PBV. 없으면 null */
    private static String carrier(Mission m) {
        return m.relay == null ? null : m.relay.ridingIn != null ? m.relay.ridingIn : m.relay.ride == null ? null : m.relay.ride.agentId;
    }

    /** 이 배송이 이미 쓰는 보관함은 뺀다 */
    private List<Lockers.Offer> lockers(Mission m) {
        Mission.Delivery d = m.delivery;
        if (d == null || m.relay != null || !MissionEngine.canChange(m, "destination") && !MissionEngine.canChange(m, "pickup")) return List.of();
        Set<String> own = d.cells().stream().map(c -> c.locker).collect(Collectors.toSet());
        return platform.lockerOffers(m.serviceId, d.size, d.temperature, d.destX, d.destY).stream().filter(o -> !own.contains(o.id())).toList();
    }

    private static List<Order> orders(Mission m) {
        if (m.delivery == null) return List.of();
        List<Mission.StoreOrder> all = m.delivery.orders();
        return IntStream.range(0, all.size()).mapToObj(i -> {
            Mission.StoreOrder o = all.get(i);
            return new Order(i, o.name, o.items, o.state, o.loaded, o.movedTo, i > 0 && o.state == Mission.StoreOrder.OrderState.REQUESTED && !m.state.isFinal());
        }).toList();
    }

    private String buyer(String token) {
        return platform.read(() -> platform.missions().stream().filter(m -> m.delivery != null && token.equals(m.delivery.token)).map(m -> m.id).findFirst().orElse(null));
    }

    /** store: 가게, items: 주문 내용, join: 하던 배달에 함께 받는지, no: 취소할 주문 */
    public record More(String store, String items, Boolean join, Integer no) {}

    /** 다른 가게의 물품을 함께 받을 때와 따로 받을 때의 도착 예상 */
    @PostMapping(path = "/api/track/{token}/orders/quote", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> quote(@PathVariable String token, @RequestBody More q) {
        return shopping(token, id -> platform.quote(id, q.store()));
    }

    /** 다른 가게에 더 주문한다. 따로 받으면 새 배달의 열쇠를 준다 */
    @PostMapping(path = "/api/track/{token}/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> more(@PathVariable String token, @RequestBody More q) {
        return shopping(token, id -> {
            String fresh = platform.orderMore(id, q.store(), q.items(), Boolean.TRUE.equals(q.join()));
            return fresh == null ? Map.of() : Map.of("token", fresh);
        });
    }

    /** 가맹점이 답하기 전에 함께 받을 주문만 취소한다 */
    @PostMapping(path = "/api/track/{token}/orders/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> cancelOrder(@PathVariable String token, @RequestBody More q) {
        return shopping(token, id -> {
            platform.cancelJoined(id, q.no() == null ? -1 : q.no());
            return Map.of();
        });
    }

    private ResponseEntity<?> shopping(String token, Function<String, Object> what) {
        String id = buyer(token);
        if (id == null) return ResponseEntity.notFound().build();
        try {
            return ResponseEntity.ok(what.apply(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    static String status(Mission m) {
        Mission.Request r = m.request();
        Mission.StoreOrder order = m.delivery == null ? null : m.delivery.order;
        if (order != null && order.state == Mission.StoreOrder.OrderState.REJECTED) return "가게가 주문을 받지 못함";
        if (m.state == Mission.State.CANCELLED) return "취소됨";
        if (r.result != null) {
            return switch (r.result) {
                case DELIVERED -> m.call != null ? "운행 완료" : "전달 완료";
                case RETURNED -> m.delivery.back != null || m.contacts.containsKey(Lockers.TAKE_BACK) ? "보내는 분이 되찾아 감" : "수령인이 없어 되가져감";
                case NO_SHOW -> m.call != null ? "타지 않아 끝남" : "화물을 받지 못해 끝남";
                case RECOVERED -> "현장에서 화물을 회수함";
                case ALIGHTED -> "중간에 내림";
                case FAILED -> m.call != null ? "운행하지 못함" : "배송하지 못함";
            };
        }
        if (m.held) return "잠시 멈춤";
        if (m.contacts.containsKey(Lockers.RECOVER)) return "현장요원이 보관함에서 회수하는 중";
        if (m.contacts.containsKey(Lockers.TAKE_BACK)) return "보관함에서 되찾아 가 주세요";
        if (m.contacts.containsKey(Lockers.COLLECT)) return "보관함에 도착함. 꺼내 가 주세요";
        if (m.contacts.containsKey(Lockers.DEPOSIT) && m.contacts.get(Lockers.DEPOSIT).phase != Mission.Contact.Phase.DONE) return "보관함에 넣기를 기다리는 중";
        if (m.delivery != null && m.relay == null && m.delivery.from != null && m.delivery.from.full && m.tasks.getFirst().agentId == null) return "보관함에 맡김. 로봇을 기다리는 중";
        if (m.disposeFor == null && m.delivery != null && m.delivery.pbv && m.tasks.stream().allMatch(t -> t.state != Mission.TaskState.RUNNING && t.state != Mission.TaskState.ASSIGNED) && m.tasks.getFirst().agentId != null) return "함께 싣는 다른 물품의 자리에 먼저 들르는 중";
        if (m.disposeFor != null) return "차량이 고장 나 조치하는 중";
        if (m.call != null && m.call.stranded && m.call.choice != Mission.Choice.REASSIGN) return m.call.choice == null ? "차량이 고장 남" : "고치기를 기다리는 중";
        if (m.state == Mission.State.REPLANNING) return "대신할 차량을 찾는 중";
        if (order != null && order.state == Mission.StoreOrder.OrderState.REQUESTED) return "가게의 답을 기다리는 중";
        if (order != null && m.tasks.getFirst().agentId == null) return "가게에서 준비하는 중";
        if (m.call != null && m.call.onHold) return "보류: 차량이 나기를 기다리는 중";
        if (m.tasks.getFirst().agentId == null) return m.call != null && m.call.reservedAt != null ? "예약됨" : "차량을 기다리는 중";
        if (m.call != null) return m.call.endEarly ? "가까운 곳에 내려 드리는 중" : m.call.onboard ? "하차지로 가는 중" : m.call.stranded ? "대체 차량을 기다리는 중" : m.tasks.getFirst().state == Mission.TaskState.COMPLETED ? "탑승지에 도착함" : "탑승지로 오는 중";
        if (m.delivery.returning) return m.cancelled ? "취소되어 화물을 되가져가는 중" : "수령인이 없어 되가져가는 중";
        if (m.relay != null && m.relay.ride != null && m.relay.ride.trouble != null) return "물품의 위치를 확인하는 중";
        if (carrier(m) != null) return "PBV에 실려 이동 중";
        return m.delivery.loaded || m.relay != null && m.relay.heldAt != null ? "배송 중" : "화물을 받으러 가는 중";
    }

    private static double[] latLon(double x, double y) {
        GeoFrame.LatLon p = ConfigSnapshot.FRAME.toLatLon(x, y);
        return new double[] {p.lat(), p.lon()};
    }
}
