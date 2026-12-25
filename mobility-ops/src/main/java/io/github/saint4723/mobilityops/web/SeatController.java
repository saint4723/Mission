package io.github.saint4723.mobilityops.web;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.PlatformService;
import io.github.saint4723.mobilityops.engine.MissionEngine;
import io.github.saint4723.mobilityops.engine.SeatBook;
import io.github.saint4723.mobilityops.mission.Reservation;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner.Visit;
import jakarta.servlet.http.HttpServletRequest;

/** 노선 좌석을 예약하고 자기 예약을 보는 화면의 API. 예약은 짐작할 수 없는 열쇠(token)를 아는 사람만 본다. */
@RestController
@RequestMapping("/api/seats")
public class SeatController {
    private final PlatformService platform;
    private final RequestGuard guard;

    public SeatController(PlatformService platform, RequestGuard guard) {
        this.platform = platform;
        this.guard = guard;
    }

    public record Service(String id, String title) {}

    /** closed: 예약을 받지 않는 까닭. waiting: 자리를 기다리는 예약 수 */
    public record Trip(String key, Instant departure, List<Visit> visits, int left, int waiting, String closed) {}

    /** lastDay: 예약할 수 있는 마지막 날, lastRegular: 정기 예약을 걸 수 있는 마지막 날 */
    public record Info(Instant now, LocalDate today, LocalDate lastDay, LocalDate lastRegular, List<Service> services, String service, LocalDate date, List<Trip> trips) {}

    /** 노선 서비스와, 고른 날의 운행편 */
    @GetMapping
    public Info info(@RequestParam(required = false) String service, @RequestParam(required = false) LocalDate date) {
        return platform.read(() -> {
            LocalDate today = platform.now().atZone(RouteMissionPlanner.KST).toLocalDate(), day = date == null ? today : date;
            List<Service> services = platform.config() == null ? List.of() : platform.config().services().entrySet().stream().filter(e -> "pbv-route".equals(e.getValue().get("serviceType")))
                    .map(e -> new Service(e.getKey(), String.valueOf(Docs.str(e.getValue(), "metadata", "title")))).toList();
            String id = services.stream().map(Service::id).filter(s -> s.equals(service)).findFirst().orElse(services.isEmpty() ? null : services.getFirst().id());
            boolean stopped = id != null && day.equals(today) && platform.stoppedAt(id) != null;
            List<Trip> trips = id == null ? List.of() : platform.seatOffers(id, day).stream().map(o -> new Trip(o.run().key(), o.run().departure(), o.run().visits(), o.left(), o.waiting(),
                    o.closed() != null ? o.closed() : stopped ? "운행을 멈춤" : null)).toList();
            return new Info(platform.now(), today, today.plusDays(SeatBook.AHEAD_DAYS), today.plusDays(SeatBook.REGULAR_DAYS), services, id, day, trips);
        });
    }

    /** legs: 하나면 편도, 둘이면 왕복. until, days: 정기 예약의 마지막 날과 요일 */
    public record Booking(List<SeatBook.Leg> legs, LocalDate until, List<String> days) {}

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> book(@RequestBody Booking q, HttpServletRequest from) {
        if (!guard.pass(from.getRemoteAddr(), System.nanoTime())) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", "요청이 너무 잦습니다. 1분 뒤에 다시 해 주세요"));
        return ResponseEntity.ok(Map.of("token", platform.bookSeat(new SeatBook.Ask(q.legs(), q.until(), q.days(), false)).token));
    }

    /** eta: 타는 정류장(타고 있으면 내리는 정류장)에 닿을 때. 오늘 운행하는 것만 */
    public record RideView(int no, String service, String trip, String from, String to, Instant boardAt, Instant alightAt, Instant eta, Reservation.RideState state, String why, String vehicle,
                           boolean cancellable, String change, Instant changeBy, boolean canKeep, List<String> orders) {}

    public record View(int no, String title, boolean regular, boolean round, String code, boolean over, Instant now, List<RideView> rides, List<Reservation.Notice> notices, List<Ad> ads) {}

    /** 가맹점이 올린 상품 소개 */
    public record Ad(String service, String store, String name, String text) {}

    private List<Ad> ads() {
        return platform.shops().stream().filter(s -> s.ad() != null).map(s -> new Ad(s.serviceId(), s.id(), s.name(), s.ad())).toList();
    }

    @GetMapping("/{token}")
    public ResponseEntity<View> view(@PathVariable String token) {
        View out = platform.read(() -> {
            Reservation v = platform.seats().byToken(token);
            return v == null ? null : view(v);
        });
        return out == null ? ResponseEntity.notFound().build() : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    private View view(Reservation v) {
        SeatBook book = platform.seats();
        LocalDate today = platform.now().atZone(RouteMissionPlanner.KST).toLocalDate();
        List<RideView> rides = java.util.stream.IntStream.range(0, v.rides.size()).mapToObj(i -> {
            Reservation.Ride r = v.rides.get(i);
            boolean on = r.state == Reservation.RideState.BOARDED, live = on || r.state == Reservation.RideState.CONFIRMED && r.boardAt.atZone(RouteMissionPlanner.KST).toLocalDate().equals(today);
            return new RideView(i, r.serviceId, r.trip, r.fromName, r.toName, r.boardAt, r.alightAt, !live ? null : on ? book.eta(r.trip, r.to, r.alightAt) : book.eta(r.trip, r.from, r.boardAt), r.state, r.why, r.agentId,
                    book.cancellable(r), r.change, r.changeBy, r.canKeep, List.copyOf(r.orders));
        }).toList();
        return new View(v.no, v.title, v.regular, v.round, v.isOver() ? null : v.code, v.isOver(), platform.now(), rides, List.copyOf(v.notices), book.homeward(v) < 0 ? List.of() : ads());
    }

    /** ride: 운행편의 순서. 취소에서 비우면 남은 것 모두. trip: 옮길 운행편, 비우면 바뀐 시각 그대로 */
    public record Change(Integer ride, String trip) {}

    @PostMapping(path = "/{token}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void cancel(@PathVariable String token, @RequestBody Change q) {
        platform.cancelSeat(own(token), q.ride());
    }

    @PostMapping(path = "/{token}/change", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void change(@PathVariable String token, @RequestBody Change q) {
        if (q.ride() == null) throw new IllegalArgumentException("고칠 운행편을 골라 주세요");
        platform.modifySeat(own(token), q.ride(), q.trip());
    }

    /** 돌아오는 운행편에서 내릴 때에 맞춰 받는 제안 */
    @GetMapping("/{token}/offers")
    public ResponseEntity<List<PlatformService.Proposal>> offers(@PathVariable String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(platform.proposals(own(token)));
    }

    public record LinkedOrder(String service, String store, String items) {}

    @PostMapping(path = "/{token}/order", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> order(@PathVariable String token, @RequestBody LinkedOrder q, HttpServletRequest from) {
        if (!guard.pass(from.getRemoteAddr(), System.nanoTime())) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", "요청이 너무 잦습니다. 1분 뒤에 다시 해 주세요"));
        return ResponseEntity.ok(Map.of("token", platform.orderHomeward(own(token), q.service(), q.store(), q.items())));
    }

    /** 정류장이나 차 안의 화면에 보일 것. rows: 정류장이면 앞으로 떠날 운행편, 차 안이면 앞으로 설 정류장. 노선이 되돌아오면 같은 정류장에 두 번 서므로 다음 정류장으로 방향을 알린다 */
    public record Display(Instant now, String title, List<Row> rows, List<Ad> ads) {}

    /** planned: 시각표의 시각, eta: 닿을 것으로 보는 때. note: 결행처럼 따로 알릴 것 */
    public record Row(String name, Instant planned, Instant eta, String note) {}

    private static final int ROWS = 6;

    /** 승객 정보 표시. 정류장은 service와 stop으로, 차 안은 vehicle로 고른다 */
    @GetMapping("/display")
    public ResponseEntity<Display> display(@RequestParam(required = false) String service, @RequestParam(required = false) String stop, @RequestParam(required = false) String vehicle) {
        Display d = platform.read(() -> vehicle != null ? inside(vehicle) : service == null || stop == null || platform.config() == null || !platform.config().services().containsKey(service) ? null : atStop(service, stop));
        return d == null ? ResponseEntity.notFound().build() : ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(d);
    }

    private Display inside(String agentId) {
        MissionEngine.RunStatus s = platform.currentRun(agentId);
        if (s == null) return new Display(platform.now(), agentId + ": 지금 운행하는 편이 없습니다", List.of(), ads());
        List<Visit> v = s.trip().visits;
        return new Display(platform.now(), agentId + (s.departed() < v.size() ? ", 다음은 " + v.get(s.departed()).name() : ""), v.stream().filter(x -> x.no() >= s.departed()).limit(ROWS)
                .map(x -> new Row(x.name(), x.arrive() == null ? x.depart() : x.arrive(), platform.seats().eta(s.trip().key, x.no(), x.arrive() == null ? x.depart() : x.arrive()), null)).toList(), ads());
    }

    private Display atStop(String service, String stop) {
        LocalDate today = platform.now().atZone(RouteMissionPlanner.KST).toLocalDate();
        List<SeatBook.Offer> all = platform.seatOffers(service, today);
        String name = all.stream().flatMap(o -> o.run().visits().stream()).filter(x -> x.stopId().equals(stop)).map(Visit::name).findFirst().orElse(null);
        if (name == null) return null;
        List<Row> rows = all.stream().filter(o -> !"운행 끝".equals(o.closed())).flatMap(o -> o.run().visits().stream().filter(x -> x.stopId().equals(stop) && x.depart() != null)
                .map(x -> new Row(o.run().visits().get(x.no() + 1).name() + " 방면", x.depart(), platform.seats().eta(o.run().key(), x.no(), x.depart()), o.closed())))
                .filter(r -> r.planned().isAfter(platform.now().minusSeconds(60)) || r.note() == null && r.eta().isAfter(platform.now())).sorted(java.util.Comparator.comparing(Row::eta)).limit(ROWS).toList();
        return new Display(platform.now(), name, rows, ads());
    }

    private Reservation own(String token) {
        Reservation v = platform.read(() -> platform.seats().byToken(token));
        if (v == null) throw new IllegalArgumentException("없는 예약입니다");
        return v;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
