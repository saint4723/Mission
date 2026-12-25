package io.github.saint4723.mobilityops.link;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.road.RoadNetwork;
import io.github.saint4723.mobilityops.road.RoadNetwork.Mode;
import io.github.saint4723.mobilityops.road.RoadNetwork.Route;

/**
 * 이동 시간과 거리. PBV는 차도로, 배송로봇은 보도로 가는 길을 따라 잰다. 신호와 정체는 평균 속도(제한 속도에 cruiseFactor를 곱한 값)로 어림한다.
 * 길망이 없거나 길에서 먼 곳은 직선으로 잰다.
 */
@Component
public class Travel {
    private final double cruise;
    private volatile RoadNetwork roads;

    public Travel(PlatformProperties props) {
        this.cruise = props.sim().cruiseFactor();
    }

    /** @param r 길망. 없으면 null */
    public void use(RoadNetwork r) {
        roads = r;
    }

    public static Mode mode(Agent a) {
        return a.capabilities().contains("navigate.road") ? Mode.CAR : Mode.WALK;
    }

    /** 지나갈 길. 속도는 차량, 구역, 도로의 제한 가운데 가장 낮은 것이다 */
    public Route route(Mode m, double kph, double x, double y, double tx, double ty) {
        RoadNetwork r = roads;
        Route found = r == null ? null : r.route(m, kph, x, y, tx, ty);
        return found == null ? RoadNetwork.straight(kph, x, y, tx, ty) : found;
    }

    Route route(Agent a, Double stepMaxKph, double x, double y, double tx, double ty) {
        return route(mode(a), stepMaxKph == null ? a.maxSpeedKph() : Math.min(a.maxSpeedKph(), stepMaxKph), x, y, tx, ty);
    }

    /** 실제로 낼 것으로 보는 속도 (m/s) */
    double speedMps(double kph) {
        return kph * cruise / 3.6;
    }

    /** a가 (x, y)에서 (tx, ty)까지 가는 시간 (초). 지나는 점들을 만들지 않으므로 후보를 견줄 때 쓴다 */
    public double seconds(Agent a, double x, double y, double tx, double ty) {
        RoadNetwork r = roads;
        double s = r == null ? Double.NaN : r.seconds(mode(a), a.maxSpeedKph(), x, y, tx, ty);
        return (Double.isNaN(s) ? RoadNetwork.straight(a.maxSpeedKph(), x, y, tx, ty).seconds() : s) / cruise;
    }

    /** now에 (x, y)에서 steps[from..to)를 하면 끝나는 시각. WAIT_UNTIL은 그 시각까지 기다린다. */
    public Instant finish(Instant now, double x, double y, List<Step> steps, int from, int to, Agent a) {
        Instant t = now;
        for (int i = from; i < to; i++) {
            Step s = steps.get(i);
            switch (s.type()) {
                case MOVE -> {
                    t = t.plus(Duration.ofMillis(Math.round(route(a, s.maxSpeedKph(), x, y, s.x(), s.y()).seconds() / cruise * 1000)));
                    x = s.x();
                    y = s.y();
                }
                case DWELL, LET_OFF -> t = t.plusSeconds(s.seconds());
                case WAIT_PASSENGERS -> t = t.plusSeconds(SimulatorLink.boardingSec(s));
                case WAIT_UNTIL, WAIT_DEPART -> t = s.until().isAfter(t) ? s.until() : t;
                case LOAD, HANDOVER, UNLOAD, DROP, GIVE, RECEIVE, BOARD, WAIT_BOARDED, WAIT_ALIGHTED -> t = t.plusSeconds(SimulatorLink.CARGO_SEC);
                case ALIGHT -> {
                    t = t.plusSeconds(SimulatorLink.CARGO_SEC);
                    x = s.x();
                    y = s.y();
                }
                case OPEN_DOOR, CLOSE_DOOR -> t = t.plusSeconds(SimulatorLink.DOOR_SEC);
            }
        }
        return t;
    }
}
