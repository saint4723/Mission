package io.github.saint4723.mobilityops.link;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** 가상 이동형 인프라. 고장은 사람이 내고, 다시 켜거나 현장에서 고치면 풀린다. */
final class SimInfra implements InfraLink {
    private static final class Unit {
        String code, log;
        double restarting; // 다시 켜는 데 남은 시간(초)
        Boolean restarted;
        boolean manual;
    }

    private final Map<String, Unit> units = new HashMap<>();
    private Instant now;

    void place(Set<String> ids) {
        units.keySet().retainAll(ids);
        ids.forEach(id -> units.computeIfAbsent(id, k -> new Unit()));
    }

    void clear() {
        units.clear();
    }

    /** @param code 고장 낼 때의 오류 코드. 고치면 null */
    void fault(String id, String code) {
        Unit u = units.get(id);
        if (u == null) throw new IllegalArgumentException("없는 이동형 인프라: " + id);
        u.code = code;
        u.log = code == null ? null : code.equals(SimulatorLink.SOFTWARE) ? "교통 정보 수집 프로그램 응답 없음, 전원과 통신 정상" : "감지기 전원 이상, 통신 정상";
        u.restarted = null;
        u.restarting = 0;
    }

    void advance(double sec, Instant t) {
        now = t;
        for (Unit u : units.values()) {
            if (u.restarting <= 0 || (u.restarting -= sec) > 0) continue;
            u.restarted = !SimulatorLink.HARDWARE.equals(u.code);
            if (u.restarted) u.code = u.log = null;
        }
    }

    @Override
    public InfraState infra(String id) {
        Unit u = units.get(id);
        return u == null ? null : new InfraState(now, u.code, u.log, u.restarted, u.manual);
    }

    @Override
    public void command(String id, InfraCommand c) {
        Unit u = units.get(id);
        if (u == null) return;
        switch (c) {
            case RESTART -> {
                u.restarting = SimulatorLink.RESTART_SEC;
                u.restarted = null;
            }
            case ALLOW_MANUAL -> u.manual = true;
            case END_MANUAL -> u.manual = false;
        }
    }
}
