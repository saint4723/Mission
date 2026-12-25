package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.INFO;
import static io.github.saint4723.mobilityops.event.EventLog.Level.WARN;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.mission.Mission.Trip;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.Reservation;
import io.github.saint4723.mobilityops.mission.Reservation.Notice;
import io.github.saint4723.mobilityops.mission.Reservation.Ride;
import io.github.saint4723.mobilityops.mission.Reservation.RideState;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner.Run;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner.Visit;

/**
 * 노선의 좌석 원장. 예약과 대기, 취소와 승계, 승차 기록 대조, 미탑승 판정을 맡는다. 차량에는 명령을 내지 않는다.
 * MissionEngine처럼 한 스레드에서만 부른다(PlatformService가 잠근다).
 */
@Component
public class SeatBook {
    /** 며칠 뒤의 운행편까지 예약을 받는지, 정기 예약은 며칠 뒤까지 거는지 */
    public static final int AHEAD_DAYS = 30, REGULAR_DAYS = 92;
    /** 승차 정류장에 닿기 얼마 전에 도착 예정을 알리고, 지금 떠나야 탈 수 있다고 알리는지 */
    private static final Duration SOON = Duration.ofMinutes(15), HURRY = Duration.ofMinutes(5);
    /** 이만큼 늦으면 심각한 지연으로 보고 알린다. 그 뒤로는 이만큼씩 더 늦을 때마다 */
    private static final int LATE_MIN = 5, LATER_MIN = 10;
    /** 운행하는 차량이 없는 채 출발 시각에서 이만큼 지나면 결행으로 본다 */
    private static final Duration UNMANNED = Duration.ofMinutes(15);
    /** 결행된 승객을 옮기거나 임시편의 좌석을 줄 때, 원래 시각에서 이만큼 떨어진 운행편까지 본다 */
    private static final Duration NEXT = Duration.ofMinutes(60);
    /** 도착 예상을 다시 어림하는 간격(초) */
    private static final int WATCH_SEC = 15;
    /** 결행을 미리 알리려고 살피는 범위 */
    private static final Duration TODAY = Duration.ofHours(24);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("M월 d일(E) HH:mm", Locale.KOREAN), HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RouteMissionPlanner planner;
    private final MissionEngine engine;
    private final EventLog events;
    private final Map<Integer, Reservation> all = new TreeMap<>();
    private final Set<Reservation> dirty = new LinkedHashSet<>();
    private ConfigSnapshot config;
    private Instant now = Instant.EPOCH;
    private int last;

    public SeatBook(RouteMissionPlanner planner, MissionEngine engine, EventLog events) {
        this.planner = planner;
        this.engine = engine;
        this.events = events;
    }

    /** @param no 이번 실행에서 마지막으로 쓴 번호 */
    public void open(List<Reservation> list, int no) {
        all.clear();
        dirty.clear();
        list.forEach(v -> all.put(v.no, v));
        last = no;
    }

    public void configure(ConfigSnapshot c, Instant t) {
        config = c;
        now = t;
    }

    public Collection<Reservation> all() {
        return all.values();
    }

    public Set<Reservation> dirty() {
        return dirty;
    }

    /** 다 끝난 예약을 내려놓는다. DB에는 남는다 */
    public void forget(Instant before) {
        all.values().removeIf(v -> v.isOver() && v.lastAt().isBefore(before));
    }

    public Reservation byToken(String token) {
        return all.values().stream().filter(v -> v.token.equals(token)).findFirst().orElse(null);
    }

    // ---------- 운행편과 남은 자리 ----------

    /** 팔 수 있는 운행편 하나. closed: 예약을 받지 않는 까닭. 받으면 null */
    public record Offer(Run run, int left, int waiting, String closed) {}

    /** 그날의 운행편. 이미 임무가 된 것은 임무의 시각을 따른다 */
    public List<Offer> offers(String serviceId, LocalDate date) {
        Map<String, Run> runs = new TreeMap<>();
        if (config != null) planner.timetable(config, serviceId, date).forEach(r -> runs.put(r.key(), r));
        engine.missions().stream().filter(m -> m.serviceId.equals(serviceId)).flatMap(m -> m.trips.stream())
                .filter(t -> t.key != null && !t.released && t.departure.atZone(RouteMissionPlanner.KST).toLocalDate().equals(date)).forEach(t -> runs.put(t.key, run(serviceId, t)));
        Map<String, Integer> sold = sold();
        Map<String, Integer> waiting = new HashMap<>();
        for (Reservation v : all.values()) for (Ride r : v.rides) if (r.state == RideState.WAITING) waiting.merge(r.trip, 1, Integer::sum);
        return runs.values().stream().sorted(Comparator.comparing(Run::departure).thenComparing(Run::key))
                .map(r -> new Offer(r, Math.max(0, r.capacity() - sold.getOrDefault(r.key(), 0)), waiting.getOrDefault(r.key(), 0), closed(r))).toList();
    }

    private static Run run(String serviceId, Trip t) {
        return new Run(t.key, serviceId, t.departure, t.capacity, t.agentId == null ? List.of() : List.of(t.agentId), t.visits);
    }

    private String closed(Run r) {
        MissionEngine.RunStatus s = engine.run(r.key());
        if (s != null && s.trip().state == TripState.CANCELLED) return "결행";
        if (s != null && (s.trip().state == TripState.COMPLETED || s.trip().state == TripState.INTERRUPTED)) return "운행 끝";
        return r.visits().size() < 2 || !r.visits().get(r.visits().size() - 2).depart().isAfter(now) ? "운행 끝" : null;
    }

    /** 이 식별자의 운행편. 시각표에도 임무에도 없으면 null */
    private Run find(String key) {
        MissionEngine.RunStatus s = engine.run(key);
        if (s != null) return run(s.mission().serviceId, s.trip());
        int cut = key == null ? -1 : key.lastIndexOf('/');
        if (cut < 0 || config == null || !key.substring(cut + 1).matches("\\d{8}-\\d{4,6}")) return null;
        LocalDate date;
        try {
            date = LocalDate.parse(key.substring(cut + 1, cut + 9), DateTimeFormatter.BASIC_ISO_DATE);
        } catch (java.time.DateTimeException e) {
            return null;
        }
        return planner.timetable(config, key.substring(0, cut), date).stream().filter(r -> r.key().equals(key)).findFirst().orElse(null);
    }

    /** 운행편 하나의 좌석 현황. ahead: 앞으로 탈 예약 승객, onboard: 타고 있는 예약 승객, waiting: 자리를 기다리는 예약 */
    public record Count(int sold, int ahead, int onboard, int waiting) {}

    public Count count(String trip) {
        int[] n = new int[4];
        for (Reservation v : all.values()) {
            for (Ride r : v.rides) {
                if (!r.trip.equals(trip)) continue;
                if (r.state == RideState.WAITING) n[3]++;
                else if (r.state != RideState.CANCELLED && r.state != RideState.ENDED) n[0]++;
                if (r.state == RideState.CONFIRMED) n[1]++;
                if (r.state == RideState.BOARDED) n[2]++;
            }
        }
        return new Count(n[0], n[1], n[2], n[3]);
    }

    /** 운행편마다 판 좌석 수. 미탑승으로 끝난 자리는 다시 팔지 않는다 */
    private Map<String, Integer> sold() {
        Map<String, Integer> out = new HashMap<>();
        for (Reservation v : all.values()) for (Ride r : v.rides) if (r.state != RideState.WAITING && r.state != RideState.CANCELLED && r.state != RideState.ENDED) out.merge(r.trip, 1, Integer::sum);
        return out;
    }

    // ---------- 예약 ----------

    /** 탈 운행편 하나. from과 to는 운행편 안의 정류장 순서 */
    public record Leg(String trip, int from, int to) {}

    /**
     * @param legs  하나면 편도, 둘이면 가는 편과 오는 편
     * @param until 정기 예약이면 마지막 날. 아니면 null
     * @param days  정기 예약에서 탈 요일 (mon, tue, ...)
     */
    public record Ask(List<Leg> legs, LocalDate until, List<String> days, boolean simAbsent) {}

    public Reservation book(Ask q) {
        List<Leg> legs = q.legs() == null ? List.of() : q.legs();
        require(!legs.isEmpty() && legs.size() <= 2 && legs.stream().allMatch(l -> l != null && l.trip() != null), "탈 운행편을 골라 주세요");
        Reservation v = new Reservation();
        v.round = legs.size() == 2;
        v.regular = q.until() != null;
        v.simAbsent = q.simAbsent();
        v.askedAt = now;
        List<Ride> first = legs.stream().map(l -> ride(find(l.trip()), l)).toList();
        require(!v.round || !first.get(1).trip.equals(first.get(0).trip) && !first.get(1).boardAt.isBefore(first.get(0).alightAt), "오는 편은 가는 편에서 내린 뒤의 운행편으로 골라 주세요");
        if (v.regular) first.forEach(r -> v.rides.addAll(spread(r, q.until(), q.days())));
        else v.rides.addAll(first);
        v.rides.sort(Comparator.comparing(r -> r.boardAt));
        v.title = first.getFirst().fromName + "에서 " + first.getFirst().toName + (v.round ? " 왕복" : "") + (v.regular ? " 정기 예약" : "");
        do v.code = "%06d".formatted(RANDOM.nextInt(1_000_000)); while (all.values().stream().anyMatch(o -> !o.isOver() && o.code.equals(v.code)));
        v.no = ++last;
        boolean seats = seats(v.rides);
        v.rides.forEach(r -> r.state = seats ? RideState.CONFIRMED : RideState.WAITING);
        all.put(v.no, v);
        String what = v.regular ? WHEN.format(kst(v.rides.getFirst().boardAt)) + "부터 " + v.rides.size() + "회" : String.join(", ", v.rides.stream().map(SeatBook::when).toList());
        if (seats) tell(v, "좌석을 예약했습니다: " + what + ". 탈 때 승차 번호를 넣어 주세요");
        else tell(v, "만석이라 대기에 올렸습니다: " + what + ". 자리가 나면 자동으로 배정하고 알립니다");
        event(v, "seatBooked", (seats ? "예약, " : "만석이라 대기 등록, ") + what);
        return v;
    }

    private Ride ride(Run run, Leg l) {
        require(run != null, "없는 운행편입니다. 다시 골라 주세요");
        String shut = closed(run);
        require(shut == null, "예약을 받지 않는 운행편입니다 (" + shut + ")");
        require(l.from() >= 0 && l.from() < l.to() && l.to() < run.visits().size(), "타는 정류장 다음에 서는 정류장을 내리는 곳으로 골라 주세요");
        MissionEngine.RunStatus s = engine.run(run.key());
        Ride r = fill(new Ride(), run, l.from(), l.to());
        require(r.boardAt.isAfter(now) && (s == null || s.departed() <= l.from()), "이미 떠난 운행편입니다");
        require(!r.boardAt.isAfter(now.plus(Duration.ofDays(AHEAD_DAYS))), AHEAD_DAYS + "일 뒤까지의 운행편만 예약할 수 있습니다");
        return r;
    }

    private static Ride fill(Ride r, Run run, int from, int to) {
        Visit a = run.visits().get(from), b = run.visits().get(to);
        r.trip = run.key();
        r.serviceId = run.serviceId();
        r.from = from;
        r.to = to;
        r.fromStop = a.stopId();
        r.toStop = b.stopId();
        r.fromName = a.name();
        r.toName = b.name();
        r.boardAt = a.depart();
        r.alightAt = b.arrive();
        return r;
    }

    /** 정기 예약을 운행일마다의 좌석으로 펼친다. 같은 시각에 떠나는 운행편이 없는 날은 건너뛴다. */
    private List<Ride> spread(Ride first, LocalDate until, List<String> days) {
        LocalDate day = kst(first.boardAt).toLocalDate();
        require(until.isAfter(day), "정기 예약의 마지막 날은 첫 운행일보다 뒤여야 합니다");
        require(!until.isAfter(kst(now).toLocalDate().plusDays(REGULAR_DAYS)), "정기 예약은 " + REGULAR_DAYS + "일 뒤까지 걸 수 있습니다");
        List<String> on = days == null || days.isEmpty() ? List.of(ConfigSnapshot.day(day)) : days;
        String time = first.trip.substring(first.trip.lastIndexOf('-'));
        List<Ride> out = new ArrayList<>(List.of(first));
        for (LocalDate d = day.plusDays(1); !d.isAfter(until); d = d.plusDays(1)) {
            if (!on.contains(ConfigSnapshot.day(d))) continue;
            planner.timetable(config, first.serviceId, d).stream().filter(r -> r.key().endsWith(time)).findFirst()
                    .map(r -> remap(r, first)).ifPresent(out::add);
        }
        require(out.size() > 1, "고른 기간과 요일에 같은 시각의 운행편이 없습니다");
        return out;
    }

    /** 다른 운행편에서 like와 같은 정류장에 타고 내리는 좌석. 그 정류장에 서지 않으면 null */
    private static Ride remap(Run run, Ride like) {
        List<Visit> v = run.visits();
        if (like.from < v.size() && like.to < v.size() && v.get(like.from).stopId().equals(like.fromStop) && v.get(like.to).stopId().equals(like.toStop)) return fill(new Ride(), run, like.from, like.to);
        for (int i = 0; i < v.size() - 1; i++) {
            if (!v.get(i).stopId().equals(like.fromStop)) continue;
            for (int k = i + 1; k < v.size(); k++) if (v.get(k).stopId().equals(like.toStop)) return fill(new Ride(), run, i, k);
        }
        return null;
    }

    /** 이 운행편들에 자리가 하나씩 다 있는지. 한 회차라도 만석이면 만석이다 */
    private boolean seats(List<Ride> rides) {
        Map<String, Integer> sold = sold();
        Map<String, Integer> room = new HashMap<>();
        return rides.stream().allMatch(r -> {
            Run run = find(r.trip);
            return run != null && closed(run) == null && room.merge(r.trip, 1, Integer::sum) + sold.getOrDefault(r.trip, 0) <= run.capacity();
        });
    }

    /** 자리가 난 만큼 대기한 순서대로 배정한다. */
    private void promote() {
        for (Reservation v : List.copyOf(all.values())) {
            List<Ride> want = v.rides.stream().filter(r -> r.state == RideState.WAITING).toList();
            if (want.isEmpty() || !seats(want)) continue;
            want.forEach(r -> r.state = RideState.CONFIRMED);
            tell(v, "자리가 나 좌석이 배정되었습니다: " + (want.size() > 2 ? when(want.getFirst()) + "부터 " + want.size() + "회" : String.join(", ", want.stream().map(SeatBook::when).toList())) + ". 타지 않으려면 취소해 주세요");
            event(v, "seatAssigned", "대기하던 좌석을 배정");
        }
    }

    // ---------- 취소와 수정 ----------

    public Reservation find(int no) {
        Reservation v = all.get(no);
        if (v == null) throw new IllegalArgumentException("없는 예약입니다");
        return v;
    }

    /** @param ride 취소할 운행편의 순서. null이면 남은 것을 모두 취소한다 */
    public void cancel(Reservation v, Integer ride) {
        List<Ride> out = (ride == null ? v.rides : List.of(at(v, ride))).stream().filter(this::cancellable).toList();
        require(!out.isEmpty(), "이미 떠났거나 끝난 예약이라 취소할 수 없습니다");
        out.forEach(r -> end(v, r, RideState.CANCELLED, "승객이 취소"));
        tell(v, (out.size() > 2 ? "남은 " + out.size() + "회를" : String.join(", ", out.stream().map(SeatBook::when).toList()) + " 예약을") + " 취소했습니다");
        event(v, "seatCancelled", out.size() + "개 운행편 취소");
        promote();
    }

    /** 출발 직전까지 취소할 수 있다 */
    public boolean cancellable(Ride r) {
        if (!r.state.ahead()) return false;
        MissionEngine.RunStatus s = engine.run(r.trip);
        return s == null || s.departed() <= r.from;
    }

    private static Ride at(Reservation v, int i) {
        require(i >= 0 && i < v.rides.size(), "없는 운행편입니다");
        return v.rides.get(i);
    }

    /**
     * 시각표가 바뀐 예약을 고친다. 기한과 관계없이 다른 운행편으로 옮길 때도 쓴다.
     *
     * @param trip 옮길 운행편. null이면 바뀐 시각 그대로 탄다
     */
    public void modify(Reservation v, int ride, String trip) {
        Ride r = at(v, ride);
        require(cancellable(r) && r.state == RideState.CONFIRMED, "고칠 수 없는 예약입니다");
        if (trip == null) {
            require(r.changeBy != null && r.canKeep, "그대로 탈 수 없으니 다른 운행편을 골라 주세요");
            Run run = find(r.trip);
            Ride now = run == null ? null : remap(run, r);
            require(now != null, "그대로 탈 수 없으니 다른 운행편을 골라 주세요");
            fill(r, run, now.from, now.to);
            settle(v, r);
            tell(v, "바뀐 시각으로 확인했습니다: " + when(r));
            return;
        }
        Run run = find(trip);
        require(run != null && !trip.equals(r.trip), "다른 운행편을 골라 주세요");
        Ride to = remap(run, r);
        require(to != null, "같은 정류장에 서지 않는 운행편입니다");
        ride(run, new Leg(trip, to.from, to.to));
        require(seats(List.of(to)), "만석이라 옮길 수 없습니다");
        fill(r, run, to.from, to.to);
        settle(v, r);
        tell(v, "예약을 옮겼습니다: " + when(r));
        event(v, "seatMoved", when(r) + "으로 옮김");
        promote();
    }

    private void settle(Reservation v, Ride r) {
        r.changeBy = null;
        r.change = null;
        r.canKeep = false;
        r.soon = r.hurry = r.arrived = r.unmanned = false;
        r.lateTold = 0;
        dirty.add(v);
    }

    /** 시각표를 새로 적용한 뒤 판 좌석을 견주어 보고, 달라진 승객에게 고쳐 달라고 한다. 대신 옮기지는 않는다. */
    public void recheck() {
        Map<String, Integer> used = new HashMap<>();
        for (Reservation v : List.copyOf(all.values())) {
            for (Ride r : v.rides) {
                if (!r.state.ahead() || !r.boardAt.isAfter(now)) continue;
                Run run = find(r.trip);
                Ride to = run == null || closed(run) != null ? null : remap(run, r);
                if (r.state == RideState.WAITING) {
                    if (to == null) {
                        end(v, r, RideState.ENDED, "시각표에서 없어짐");
                        tell(v, when(r) + " 운행편이 시각표에서 없어져 대기를 끝냈습니다");
                    } else {
                        fill(r, run, to.from, to.to);
                    }
                    continue;
                }
                boolean full = to != null && used.merge(r.trip, 1, Integer::sum) > run.capacity();
                boolean moved = to != null && (Duration.between(r.boardAt, to.boardAt).abs().toSeconds() >= 60 || to.from != r.from || to.to != r.to);
                if (to != null && !full && !moved) {
                    if (r.changeBy != null) settle(v, r); // 다시 처음 시각표로 돌아옴
                    continue;
                }
                String change = to == null ? "이 운행편이 없어졌습니다" : full ? "좌석이 줄어 자리가 없습니다" : "출발 시각이 " + HM.format(kst(to.boardAt)) + "으로 바뀌었습니다";
                if (r.changeBy != null && change.equals(r.change)) continue;
                r.change = change;
                r.canKeep = to != null && !full;
                r.changeBy = deadline(r.boardAt);
                tell(v, "시각표가 바뀌었습니다. " + when(r) + ": " + change + ". " + WHEN.format(kst(r.changeBy)) + "까지 " + (r.canKeep ? "그대로 탈지 다른 운행편으로 옮길지" : "다른 운행편을") + " 골라 주세요. 고르지 않으면 취소됩니다");
                event(v, "seatChange", when(r) + ": " + change);
            }
        }
        promote();
    }

    /** 하루 안에, 늦어도 떠나기 한 시간 전까지 고친다. 곧 떠나면 떠날 때까지 */
    private Instant deadline(Instant boardAt) {
        Instant day = now.plus(Duration.ofDays(1)), hour = boardAt.minus(Duration.ofHours(1));
        Instant by = day.isBefore(hour) ? day : hour;
        return by.isAfter(now.plus(Duration.ofMinutes(10))) ? by : boardAt;
    }

    /** 타려던 운행편이 없어졌거나 자리가 줄어든 승객을, 곧 뒤따르는 운행편에 자리가 있으면 옮기고 없으면 예약을 끝낸다. */
    private void displace(Reservation v, Ride r, String why) {
        String before = when(r);
        for (Offer o : offers(r.serviceId, kst(r.boardAt).toLocalDate())) {
            Ride to = o.closed() != null || o.left() == 0 || o.run().key().equals(r.trip) ? null : remap(o.run(), r);
            if (to == null || !to.boardAt.isAfter(r.boardAt) || !to.boardAt.isAfter(now) || to.boardAt.isAfter(r.boardAt.plus(NEXT))) continue;
            MissionEngine.RunStatus s = engine.run(to.trip);
            if (s != null && s.departed() > to.from) continue;
            fill(r, o.run(), to.from, to.to);
            settle(v, r);
            tell(v, before + " 운행편이 " + why + " " + when(r) + " 운행편으로 옮겼습니다. 타지 않으려면 취소해 주세요");
            event(v, "seatMoved", why + " " + when(r) + "으로 옮김");
            return;
        }
        end(v, r, RideState.ENDED, "결행");
        tell(v, before + " 운행편이 " + why + " 예약을 끝냈습니다. 옮길 수 있는 다음 운행편이 없습니다");
        event(v, "seatEnded", why + " 예약을 끝냄");
    }

    /** 이 운행편의 승객에게 알린다. */
    public void notice(String trip, boolean onboard, String text) {
        for (Reservation v : all.values()) if (v.rides.stream().anyMatch(r -> r.trip.equals(trip) && (r.state == RideState.BOARDED || !onboard && r.state == RideState.CONFIRMED))) tell(v, text);
    }

    /** 임시편이 생겼다. 그 무렵의 운행편에서 기다리던 승객에게 등록한 순서대로 좌석을 준다. */
    public void opened(String trip) {
        Run run = find(trip);
        for (Reservation v : List.copyOf(all.values())) {
            if (v.regular || v.round || v.rides.getFirst().state != RideState.WAITING) continue; // 여러 운행편을 함께 기다리는 예약은 나누지 않는다
            Ride r = v.rides.getFirst(), to = r.serviceId.equals(run.serviceId()) ? remap(run, r) : null;
            if (to == null || Duration.between(r.boardAt, to.boardAt).abs().compareTo(NEXT) > 0) continue;
            String added = HM.format(kst(run.departure())) + " 임시편이 추가되었습니다. ";
            if (!seats(List.of(to))) {
                tell(v, added + "그 편도 만석이라 계속 기다립니다");
                continue;
            }
            fill(r, run, to.from, to.to);
            settle(v, r);
            r.state = RideState.CONFIRMED;
            tell(v, added + "좌석이 배정되었습니다: " + when(r) + ". 타지 않으려면 취소해 주세요");
            event(v, "seatAssigned", "임시편에 배정");
        }
    }

    /** 정원이 작은 차량으로 바뀌어 넘친 좌석을 나중에 예약한 승객부터 처리한다. */
    private void fit(MissionEngine.RunStatus s) {
        int over = sold().getOrDefault(s.trip().key, 0) - s.trip().capacity;
        if (over <= 0) return;
        for (Reservation v : List.copyOf(all.values()).reversed()) {
            for (Ride r : v.rides) {
                if (over == 0 || !r.trip.equals(s.trip().key) || r.state != RideState.CONFIRMED) continue;
                displace(v, r, "차량이 바뀌어 좌석이 줄어");
                over--;
            }
        }
    }

    private void end(Reservation v, Ride r, RideState s, String why) {
        r.state = s;
        r.why = why;
        r.endedAt = now;
        r.changeBy = null;
        r.change = null;
        dirty.add(v);
        if ((s == RideState.CANCELLED || s == RideState.ENDED) && !r.orders.isEmpty()) tell(v, r.toName + "에서 내릴 때에 맞춘 주문은 그대로 갑니다. 필요 없으면 주문 화면에서 취소하거나 받는 곳을 바꿔 주세요");
    }

    /** 이 예약에서 다음에 돌아오는 운행편: 오늘 아직 내리지 않은 것 가운데 마지막. 없으면 -1 */
    public int homeward(Reservation v) {
        for (int i = v.rides.size() - 1; i >= 0; i--) {
            Ride r = v.rides.get(i);
            if ((r.state == RideState.CONFIRMED || r.state == RideState.BOARDED) && r.alightAt.isAfter(now) && kst(r.boardAt).toLocalDate().equals(kst(now).toLocalDate())) return i;
        }
        return -1;
    }

    /** 내릴 때에 맞춘 주문을 냈다. */
    public void ordered(Reservation v, Ride r, String token, String text) {
        r.orders.add(token);
        tell(v, text);
    }

    // ---------- 승하차 ----------

    /** 확인 결과. 차량의 인증 단말에 보인다 */
    public record Check(boolean ok, String text) {}

    /** 승객이 차량의 인증 단말에 번호를 넣었다. 승차 기록을 좌석 원장과 대조한다. 이미 탄 승객이면 하차 기록이다. */
    public Check present(String agentId, String code) {
        MissionEngine.RunStatus s = engine.runAt(agentId);
        require(s != null && s.open(), "정류장에서 문이 열려 있을 때만 확인할 수 있습니다");
        for (Reservation v : all.values()) {
            if (!v.code.equals(code == null ? "" : code.strip())) continue;
            for (Ride r : v.rides) {
                if (!r.trip.equals(s.trip().key)) continue;
                if (r.state == RideState.BOARDED) return alight(v, r);
                if (r.state == RideState.CONFIRMED && s.at() < r.to) return board(v, r, agentId);
                if (r.state == RideState.WAITING) return denied(s, v, "좌석을 받지 못한 대기 예약");
            }
            return denied(s, v, "이 운행편의 예약이 아님");
        }
        return denied(s, null, "예약에 없는 번호");
    }

    private Check denied(MissionEngine.RunStatus s, Reservation v, String why) {
        events.add("boardingDenied", WARN, s.mission().id, null, s.agentId(), s.agentId() + " 승차 확인 실패: " + why + (v == null ? "" : " (좌석 예약 " + v.no + "번)"));
        return new Check(false, why);
    }

    private Check board(Reservation v, Ride r, String agentId) {
        r.state = RideState.BOARDED;
        r.boardedAt = now;
        r.agentId = agentId;
        r.changeBy = null;
        tell(v, agentId + "에 탔습니다. " + r.toName + "에 " + HM.format(kst(r.alightAt)) + "쯤 도착합니다");
        event(v, "seatBoarded", r.fromName + "에서 " + agentId + "에 승차");
        return new Check(true, "확인되었습니다. " + r.toName + "까지 갑니다");
    }

    private Check alight(Reservation v, Ride r) {
        r.alightedAt = now;
        done(v, r);
        return new Check(true, "하차를 확인했습니다");
    }

    private void done(Reservation v, Ride r) {
        end(v, r, RideState.DONE, null);
        event(v, "seatAlighted", r.toName + "에서 하차" + (r.alightedAt == null ? " (하차 인증 없음)" : ""));
    }

    /** 이 운행편에 타고 있는 예약 승객 수 */
    public int onboard(String trip) {
        return (int) all.values().stream().flatMap(v -> v.rides.stream()).filter(r -> r.trip.equals(trip) && r.state == RideState.BOARDED).count();
    }

    // ---------- 시간이 가면서 하는 일 ----------

    /** @param virtual 가상 차량이면 승객이 저절로 타고 내린다 */
    public void tick(Instant t, java.util.function.Predicate<String> virtual) {
        now = t;
        boolean watch = t.getEpochSecond() % WATCH_SEC == 0, freed = false;
        Map<String, MissionEngine.RunStatus> seen = new HashMap<>();
        for (Reservation v : all.values()) {
            for (Ride r : v.rides) {
                if (r.changeBy != null && !r.changeBy.isAfter(now)) {
                    String when = when(r);
                    end(v, r, RideState.CANCELLED, "기한 안에 고치지 않음");
                    tell(v, "기한 안에 고르지 않아 " + when + " 예약을 취소했습니다");
                    event(v, "seatCancelled", "시각표 변경 뒤 고치지 않아 취소");
                    freed = true;
                }
                if (r.state == RideState.WAITING && !r.boardAt.isAfter(now)) {
                    end(v, r, RideState.ENDED, "자리가 나지 않음");
                    tell(v, when(r) + " 운행편은 끝내 자리가 나지 않아 대기를 끝냈습니다");
                    freed = true; // 정기 예약은 남은 회차에 자리가 있을 수 있다
                }
                if (r.state != RideState.CONFIRMED && r.state != RideState.BOARDED || r.boardAt.isAfter(now.plus(watch ? TODAY : SOON.multipliedBy(4)))) continue;
                MissionEngine.RunStatus s = seen.computeIfAbsent(r.trip, engine::run);
                if (s != null && (s.trip().state == TripState.CANCELLED || s.trip().state == TripState.INTERRUPTED)) lost(v, r);
                else if (s == null) unmanned(v, r);
                else if (r.state == RideState.CONFIRMED) expecting(v, r, s, watch, virtual);
                else riding(v, r, s, watch, virtual);
            }
        }
        if (watch) seen.values().stream().filter(Objects::nonNull).toList().forEach(this::fit);
        if (freed) promote();
    }

    private void lost(Reservation v, Ride r) {
        if (r.state == RideState.CONFIRMED) {
            displace(v, r, "결행되어");
            return;
        }
        end(v, r, RideState.ENDED, "운행 중단");
        tell(v, "운행을 여기서 마칩니다. 내려서 가까운 정류장의 다음 운행편을 이용해 주세요. 현장요원이 있으면 안내에 따라 주세요");
        event(v, "seatEnded", "타고 있던 운행편이 중단됨");
    }

    /** 맡은 임무가 없는 운행편. 서비스를 멈춰 두었으면 다시 시작할 수 있으므로 조금 기다려 본다. */
    private void unmanned(Reservation v, Ride r) {
        if (r.boardAt.isAfter(now)) return;
        if (!r.unmanned) {
            r.unmanned = true;
            tell(v, when(r) + " 운행편이 아직 떠나지 못했습니다. 운행을 기다리고 있습니다");
        }
        if (r.boardAt.plus(UNMANNED).isAfter(now)) return;
        end(v, r, RideState.ENDED, "결행");
        tell(v, when(r) + " 운행편이 결행되어 예약을 끝냈습니다");
        event(v, "seatEnded", "운행하지 않은 운행편이라 예약을 끝냄");
    }

    private void expecting(Reservation v, Ride r, MissionEngine.RunStatus s, boolean watch, java.util.function.Predicate<String> virtual) {
        if (s.departed() > r.from) {
            end(v, r, RideState.NO_SHOW, "타지 않은 채 차량이 떠남");
            tell(v, r.fromName + "에서 타지 않아 " + when(r) + " 예약이 미탑승으로 끝났습니다");
            event(v, "seatNoShow", r.fromName + "에서 타지 않아 미탑승으로 끝냄");
            return;
        }
        if (s.at() == r.from && s.open()) {
            if (!r.arrived) {
                r.arrived = true;
                tell(v, s.agentId() + "가 " + r.fromName + "에 도착했습니다. " + HM.format(kst(r.boardAt)) + "에 떠납니다. 문 옆 단말에 승차 번호를 넣어 주세요");
            }
            if (!v.simAbsent && virtual.test(s.agentId())) board(v, r, s.agentId());
            return;
        }
        if (!watch) return;
        Instant eta = eta(r.trip, r.from, r.boardAt);
        late(v, r, eta, r.boardAt);
        Duration left = Duration.between(now, eta);
        if (!r.soon && left.compareTo(SOON) <= 0) {
            r.soon = true;
            tell(v, r.fromName + "에 " + HM.format(kst(eta)) + "쯤 도착할 예정입니다");
        }
        if (!r.hurry && left.compareTo(HURRY) <= 0) {
            r.hurry = true;
            tell(v, "지금 출발해야 탑승할 수 있어요. " + r.fromName + " " + HM.format(kst(eta)));
        }
    }

    private void riding(Reservation v, Ride r, MissionEngine.RunStatus s, boolean watch, java.util.function.Predicate<String> virtual) {
        if (s.departed() > r.to || s.trip().state == TripState.COMPLETED) {
            done(v, r);
        } else if (s.at() == r.to && s.open()) {
            if (!r.nearing) {
                r.nearing = true;
                tell(v, r.toName + "에 도착했습니다. 내릴 때도 승차 번호를 넣어 주세요");
            }
            if (virtual.test(s.agentId())) alight(v, r);
        } else if (watch) {
            late(v, r, eta(r.trip, r.to, r.alightAt), r.alightAt);
        }
    }

    /** 닿을 때. 차량이 아직 그 운행편을 맡아 움직이지 않으면 시각표를 따른다 */
    public Instant eta(String trip, int visit, Instant planned) {
        Instant at = engine.arrival(trip, visit);
        return at != null ? at : planned.isAfter(now) ? planned : now;
    }

    private void late(Reservation v, Ride r, Instant eta, Instant planned) {
        int min = (int) Duration.between(planned, eta).toMinutes();
        if (min < (r.lateTold == 0 ? LATE_MIN : r.lateTold + LATER_MIN)) return;
        r.lateTold = min;
        tell(v, "운행이 " + min + "분쯤 늦습니다. " + (r.state == RideState.BOARDED ? r.toName : r.fromName) + "에 " + HM.format(kst(eta)) + "쯤 도착할 예정입니다");
    }

    // ---------- 시뮬레이션 ----------

    /** 앞으로 두 시간 안의 운행편에 아무 정류장이나 골라 예약을 n건 넣는다. 만석이면 대기에 오른다 */
    public int random(String serviceId, int n) {
        List<Run> runs = offers(serviceId, kst(now).toLocalDate()).stream().filter(o -> o.closed() == null).map(Offer::run)
                .filter(r -> r.departure().isAfter(now) && r.departure().isBefore(now.plus(Duration.ofHours(2)))).toList();
        require(!runs.isEmpty(), "두 시간 안에 떠나는 운행편이 없습니다");
        for (int i = 0; i < n; i++) {
            Run run = runs.get(RANDOM.nextInt(runs.size()));
            int from = RANDOM.nextInt(run.visits().size() - 1), to = from + 1 + RANDOM.nextInt(run.visits().size() - 1 - from);
            book(new Ask(List.of(new Leg(run.key(), from, to)), null, null, RANDOM.nextInt(10) == 0));
        }
        return n;
    }

    // ---------- 도움 ----------

    private void tell(Reservation v, String text) {
        v.notices.add(new Notice(now, text));
        dirty.add(v);
    }

    private void event(Reservation v, String type, String text) {
        events.add(type, INFO, null, null, null, "좌석 예약 " + v.no + "번: " + text);
    }

    private static String when(Ride r) {
        return WHEN.format(kst(r.boardAt)) + " " + r.fromName;
    }

    private static ZonedDateTime kst(Instant t) {
        return t.atZone(RouteMissionPlanner.KST);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
