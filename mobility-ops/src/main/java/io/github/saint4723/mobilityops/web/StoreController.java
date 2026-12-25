package io.github.saint4723.mobilityops.web;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.StoreOrder;
import io.github.saint4723.mobilityops.mission.Mission.StoreOrder.OrderState;
import io.github.saint4723.mobilityops.mission.TemplateExpander;

/** 가맹점이 자기 가게의 주문만 보는 화면의 API. 가게마다 다른 열쇠를 아는 사람만 쓸 수 있다. 받는 사람의 위치나 다른 가게의 주문은 보이지 않는다. */
@RestController
public class StoreController {
    private static final int SHOW_DONE = 10;

    private final PlatformService platform;

    public StoreController(PlatformService platform) {
        this.platform = platform;
    }

    /** code: 로봇에 넣을 비밀번호, 아직 쓸 일이 없으면 null. returning: 돌아온 물품을 받을 때. canDeclare: 문이 열려 있어 다 옮겼다고 알릴 수 있는지 */
    public record OrderView(String missionId, int no, String title, String items, OrderState state, Instant askedAt, int cookMin, Instant readyAt, String robot, String note, String code, boolean returning, boolean canDeclare) {}

    /** ad: 노선 승객에게 보이고 있는 상품 소개, 없으면 null */
    public record StoreView(String name, String ad, Instant now, List<OrderView> orders) {}

    private PlatformService.Shop shop(String token) {
        return platform.shops().stream().filter(s -> s.token().equals(token)).findFirst().orElse(null);
    }

    @GetMapping("/api/store/{token}")
    public ResponseEntity<StoreView> store(@PathVariable String token) {
        PlatformService.Shop s = shop(token);
        if (s == null) return ResponseEntity.notFound().build();
        List<OrderView> all = platform.read(() -> {
            List<OrderView> out = new ArrayList<>();
            for (Mission m : platform.missions()) {
                if (m.delivery == null || !m.serviceId.equals(s.serviceId())) continue;
                List<StoreOrder> orders = m.delivery.orders();
                for (int i = 0; i < orders.size(); i++) if (orders.get(i).store.equals(s.id())) out.add(view(m, i, orders.get(i)));
            }
            return out;
        });
        List<OrderView> shown = new ArrayList<>(all.stream().filter(o -> o.note() == null).sorted(Comparator.comparing(OrderView::askedAt)).toList());
        shown.addAll(all.stream().filter(o -> o.note() != null).sorted(Comparator.comparing(OrderView::askedAt).reversed()).limit(SHOW_DONE).toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new StoreView(s.name(), s.ad(), platform.now(), shown));
    }

    /** note가 있으면 가게가 더 할 일이 없는 주문이다 */
    private static OrderView view(Mission m, int no, StoreOrder o) {
        Mission.Contact back = no == 0 ? m.contacts.get(TemplateExpander.RETURN) : null;
        boolean returning = back != null && back.staff && !m.delivery.returnToBase && !m.state.isFinal();
        Mission.Contact c = returning ? back : o.state == OrderState.ACCEPTED && !m.state.isFinal() ? m.contacts.get(o.contact) : null;
        boolean open = c != null && c.phase.compareTo(Mission.Contact.Phase.CONFIRMED) < 0;
        String note = o.state == OrderState.REJECTED ? "받지 않음: " + o.reason : o.state == OrderState.CANCELLED ? o.movedTo != null ? "따로 배달로 바뀜" : "고객이 취소함"
                : open || o.state == OrderState.REQUESTED ? null : o.loaded ? m.cancelled && no == 0 ? "취소되어 돌려받음" : "로봇에 실음" : m.state.isFinal() ? "끝남" : null;
        String robot = m.tasks.getFirst().agentId;
        return new OrderView(m.id, no, m.title, o.items, o.state, o.askedAt, o.cookMin, o.readyAt, robot, note, open ? c.code : null, returning, open && c.phase == Mission.Contact.Phase.OPEN);
    }

    public record Ad(String text) {}

    /** 노선 승객에게 보일 상품 소개를 올리거나, 비워서 내린다 */
    @PostMapping(path = "/api/store/{token}/ad", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> ad(@PathVariable String token, @RequestBody Ad q) {
        PlatformService.Shop s = shop(token);
        if (s == null) return ResponseEntity.notFound().build();
        try {
            platform.advertise(s, q.text());
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    /** cookMin: 받아들일 때의 조리 시간(분), reason: 받지 않는 까닭 */
    public record Answer(String missionId, int no, Integer cookMin, String reason) {}

    @PostMapping(path = "/api/store/{token}/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> act(@PathVariable String token, @PathVariable String action, @RequestBody Answer q) {
        PlatformService.Shop s = shop(token);
        String contact = s == null ? null : platform.read(() -> platform.missions().stream().filter(m -> m.id.equals(q.missionId()) && m.delivery != null && m.serviceId.equals(s.serviceId()))
                .filter(m -> q.no() >= 0 && q.no() < m.delivery.orders().size() && m.delivery.orders().get(q.no()).store.equals(s.id()))
                .map(m -> view(m, q.no(), m.delivery.orders().get(q.no())).returning() ? TemplateExpander.RETURN : m.delivery.orders().get(q.no()).contact).findFirst().orElse(null));
        if (contact == null) return ResponseEntity.notFound().build();
        try {
            switch (action) {
                case "accept" -> platform.acceptOrder(q.missionId(), q.no(), q.cookMin());
                case "reject" -> platform.rejectOrder(q.missionId(), q.no(), q.reason());
                case "declare" -> platform.declareByCustomer(q.missionId(), contact);
                default -> {
                    return ResponseEntity.notFound().build();
                }
            }
            return ResponseEntity.ok(Map.of());
        } catch (IllegalArgumentException e) { // 누르는 사이에 고객이 취소함
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }
}
