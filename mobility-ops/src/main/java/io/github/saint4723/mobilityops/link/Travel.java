package io.github.saint4723.mobilityops.link;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** 직선 거리와 평균 속도로 이동 시간을 어림한다. 도로망은 아직 쓰지 않는다. */
public final class Travel {
    private Travel() {}

    public static double speedMps(double agentMaxKph, Double stepMaxKph, double cruiseFactor) {
        double kph = stepMaxKph == null ? agentMaxKph : Math.min(agentMaxKph, stepMaxKph);
        return kph * cruiseFactor / 3.6;
    }

    /** now에 (x, y)에서 steps[from..to)를 하면 끝나는 시각. WAIT_UNTIL은 그 시각까지 기다린다. */
    public static Instant finish(Instant now, double x, double y, List<Step> steps, int from, int to, double agentMaxKph, double cruise) {
        Instant t = now;
        for (int i = from; i < to; i++) {
            Step s = steps.get(i);
            switch (s.type()) {
                case MOVE -> {
                    double d = Math.hypot(s.x() - x, s.y() - y);
                    t = t.plus(Duration.ofMillis(Math.round(d / speedMps(agentMaxKph, s.maxSpeedKph(), cruise) * 1000)));
                    x = s.x();
                    y = s.y();
                }
                case DWELL -> t = t.plusSeconds(s.seconds());
                case WAIT_UNTIL -> t = s.until().isAfter(t) ? s.until() : t;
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
