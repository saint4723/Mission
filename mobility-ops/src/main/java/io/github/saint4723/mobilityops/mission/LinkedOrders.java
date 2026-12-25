package io.github.saint4723.mobilityops.mission;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.link.Travel;

/** 노선 승객이 돌아오는 운행편에서 내릴 때에 맞춰 가까운 무인보관함에서 물품을 받게 하는 연계 제안을 낸다. 칸은 주문할 때 잡는다. */
public final class LinkedOrders {
    /** 내린 정류장에서 걸어갈 만한 거리 */
    private static final double WALK_M = 300;
    /** 내리기 이만큼 전에 보관함에 넣는다. 조리가 끝난 때부터 싣고 넣는 시간도 여기에 든다 */
    public static final Duration EARLY = Duration.ofMinutes(10);
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private LinkedOrders() {}

    /**
     * 가게 하나의 제안.
     *
     * @param at       승객이 내릴 때. 이때 보관함에 들어 있다
     * @param travelSec 가게에서 보관함까지 로봇이 가는 시간(초)
     * @param why      제안할 수 없는 까닭. 제안하면 null
     */
    public record Offer(String locker, String lockerName, Instant at, long travelSec, String why) {
        static Offer none(String why) {
            return new Offer(null, null, null, 0, why);
        }
    }

    /** 가게의 조리 시간, 로봇이 가는 시간, 보관함의 빈 칸과 여는 시간까지 따져 그 시각에 받을 수 있는지 본다. */
    public static Offer offer(ConfigSnapshot cfg, Travel travel, String serviceId, double x, double y, int cookMin, String size, String temperature, Reservation.Ride ride, Instant arrive, Lockers.Ledger ledger, Instant now) {
        Map<String, Object> svc = cfg.services().get(serviceId);
        Map<String, Object> stop = stop(cfg, ride.serviceId, ride.toStop);
        if (stop == null) return Offer.none("내리는 정류장을 찾을 수 없습니다");
        for (Instant t : List.of(now, arrive)) {
            String closed = ConfigSnapshot.closed(svc, t.atZone(RouteMissionPlanner.KST));
            if (closed != null) return Offer.none((t == now ? "지금은 배달의 " : "내리실 때는 배달의 ") + closed);
        }
        double sx = Docs.num(Docs.get(stop, "location", "x")), sy = Docs.num(Docs.get(stop, "location", "y"));
        // 칸은 지금 잡고, 내릴 때도 열려 있어야 한다
        List<String> later = Lockers.offers(cfg, serviceId, size, temperature, sx, sy, ledger, arrive).stream().map(Lockers.Offer::id).toList();
        List<Lockers.Offer> near = Lockers.offers(cfg, serviceId, size, temperature, sx, sy, ledger, now).stream().filter(l -> later.contains(l.id()) && Math.hypot(l.x() - sx, l.y() - sy) <= WALK_M).toList();
        if (near.isEmpty()) return Offer.none(ride.toName + " 가까이에 지금 쓸 수 있는 무인보관함이 없습니다");
        var local = now.atZone(RouteMissionPlanner.KST);
        List<Agent> robots = cfg.assignedAgents(serviceId, local.toLocalDate(), local.toLocalTime()).stream().map(cfg.agents()::get).filter(a -> a != null).toList();
        if (robots.isEmpty()) return Offer.none("지금 배달할 로봇이 없습니다");
        Lockers.Offer l = near.getFirst();
        long sec = (long) robots.stream().mapToDouble(a -> travel.seconds(a, x, y, l.x(), l.y())).max().orElseThrow();
        Instant ready = now.plus(Duration.ofMinutes(cookMin)).plusSeconds(sec).plus(EARLY);
        if (ready.isAfter(arrive)) return Offer.none("내리는 " + hm(arrive) + "까지 준비할 수 없습니다. 가장 빨라야 " + hm(ready) + "입니다");
        return new Offer(l.id(), l.name(), arrive, sec, null);
    }

    /** 조리를 끝낼 때. 내리기 전에 넣을 수 있게 맞춘다 */
    public static Instant readyBy(Offer o) {
        return o.at().minusSeconds(o.travelSec()).minus(EARLY);
    }

    private static Map<String, Object> stop(ConfigSnapshot cfg, String serviceId, String stopId) {
        Map<String, Object> route = cfg.routes().get(Docs.str(cfg.services().get(serviceId), "pbvRoute", "route"));
        return route == null ? null : Docs.maps(route, "stops").stream().filter(s -> stopId.equals(s.get("id"))).findFirst().orElse(null);
    }

    private static String hm(Instant t) {
        return HM.format(t.atZone(RouteMissionPlanner.KST));
    }
}
