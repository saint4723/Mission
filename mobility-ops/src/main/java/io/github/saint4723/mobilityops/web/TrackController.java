package io.github.saint4723.mobilityops.web;

import java.time.Instant;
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

import io.github.saint4723.mission.core.GeoFrame;
import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;

/** 고객이 자기 요청 하나만 보는 화면의 API. 짐작할 수 없는 열쇠(token)를 아는 사람만 볼 수 있고, 할 수 있는 일은 취소뿐이다. */
@RestController
public class TrackController {
    private final PlatformService platform;
    private final MissionEngine engine;
    private final FleetRegistry fleet;
    private final EventLog events;

    public TrackController(PlatformService platform, MissionEngine engine, FleetRegistry fleet, EventLog events) {
        this.platform = platform;
        this.engine = engine;
        this.fleet = fleet;
        this.events = events;
    }

    public record Message(Instant at, String text) {}

    /** cancellable: 고객이 지금 취소할 수 있는지. due: 배송은 기한, 호출은 탑승 예정 시각. eta: 도착 예상. vehicle: 이 요청을 맡아 움직이는 차량이 있을 때만 */
    public record Track(String title, boolean call, String status, boolean done, boolean cancellable, Instant now, Instant due, Instant eta, String vehicle, double[] vehicleAt, double[] pickup,
                        double[] destination, List<Message> messages) {}

    @GetMapping("/api/track/{token}")
    public ResponseEntity<Track> track(@PathVariable String token) {
        Track t = platform.read(() -> platform.missions().stream().filter(m -> m.request() != null && token.equals(m.request().token)).findFirst().map(this::view).orElse(null));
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

    private Track view(Mission m) {
        Mission.Request r = m.request();
        boolean done = m.state.isFinal() || r.result != null;
        Mission.Task now = done ? null : m.tasks.stream().filter(t -> t.agentId != null && (t.state == Mission.TaskState.RUNNING || t.state == Mission.TaskState.ASSIGNED)).reduce((a, b) -> b).orElse(null);
        VehicleState v = now == null ? null : fleet.state(now.agentId);
        boolean known = m.tasks.getFirst().agentId != null; // 맡을 차량이 정해지기 전의 예상은 믿을 수 없다
        return new Track(m.title, m.call != null, status(m), done, MissionEngine.customerCanCancel(m), platform.now(), r.deadline, done || !known ? null : engine.eta(m), v == null ? null : v.agentId(),
                v == null ? null : latLon(v.x(), v.y()), latLon(r.pickupX, r.pickupY), latLon(r.destX, r.destY),
                events.notices(m.id).stream().map(e -> new Message(e.at(), e.message().substring(e.message().indexOf(": ") + 2))).toList());
    }

    static String status(Mission m) {
        Mission.Request r = m.request();
        if (m.state == Mission.State.CANCELLED) return "취소됨";
        if (r.result != null) {
            return switch (r.result) {
                case DELIVERED -> m.call != null ? "운행 완료" : "전달 완료";
                case RETURNED -> "수령인이 없어 되가져감";
                case NO_SHOW -> "타지 않아 끝남";
                case FAILED -> m.call != null ? "운행하지 못함" : "배송하지 못함";
            };
        }
        if (m.held) return "잠시 멈춤";
        if (m.state == Mission.State.REPLANNING) return "대신할 차량을 찾는 중";
        if (m.tasks.getFirst().agentId == null) return m.call != null && m.call.reservedAt != null ? "예약됨" : "차량을 기다리는 중";
        if (m.call != null) return m.call.onboard ? "하차지로 가는 중" : m.call.stranded ? "대체 차량을 기다리는 중" : m.tasks.getFirst().state == Mission.TaskState.COMPLETED ? "탑승지에 도착함" : "탑승지로 오는 중";
        if (m.delivery.noShow) return "수령인이 없어 되가져가는 중";
        return m.delivery.loaded || m.relay != null && m.relay.heldAt != null ? "배송 중" : "화물을 받으러 가는 중";
    }

    private static double[] latLon(double x, double y) {
        GeoFrame.LatLon p = ConfigSnapshot.FRAME.toLatLon(x, y);
        return new double[] {p.lat(), p.lon()};
    }
}
