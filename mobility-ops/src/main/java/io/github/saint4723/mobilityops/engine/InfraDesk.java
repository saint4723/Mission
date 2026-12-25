package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.ALERT;
import static io.github.saint4723.mobilityops.event.EventLog.Level.INFO;
import static io.github.saint4723.mobilityops.event.EventLog.Level.WARN;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.link.InfraLink;
import io.github.saint4723.mobilityops.link.InfraLink.InfraCommand;
import io.github.saint4723.mobilityops.link.InfraLink.InfraState;
import io.github.saint4723.mobilityops.mission.InfraFault;
import io.github.saint4723.mobilityops.mission.Mission;

/** 이동형 인프라의 장애를 원격 재기동이나 현장 출동으로 푼다. 장치마다 따로 다루고, 차량의 임무에는 손대지 않는다. */
@Component
public class InfraDesk {
    /** 현장 조작 허용과 재기동의 답을 기다리는 시간 */
    private static final Duration ALLOW = Duration.ofSeconds(30), RESTART = Duration.ofMinutes(2);

    private final InfraLink link;
    private final EventLog events;
    private final Map<Integer, InfraFault> all = new LinkedHashMap<>();
    private final Set<InfraFault> dirty = new HashSet<>();
    private Map<String, Map<String, Object>> units = Map.of();
    private int last;
    private Instant now;

    public InfraDesk(InfraLink link, EventLog events) {
        this.link = link;
        this.events = events;
    }

    /** @param no 이번 실행에서 마지막으로 쓴 번호 */
    public void open(List<InfraFault> open, int no) {
        all.clear();
        dirty.clear();
        open.forEach(f -> all.put(f.no, f));
        last = no;
    }

    public void configure(ConfigSnapshot c) {
        units = c.infra();
    }

    public List<InfraFault> faults() {
        return all.values().stream().filter(f -> !f.isClosed()).toList();
    }

    public Set<InfraFault> dirty() {
        return dirty;
    }

    public void saved() {
        dirty.clear();
        all.values().removeIf(InfraFault::isClosed);
    }

    public InfraFault byWorker(String token) {
        return faults().stream().filter(f -> token.equals(f.workerToken)).findFirst().orElse(null);
    }

    public void tick(Instant t) {
        now = t;
        for (Map<String, Object> u : units.values()) {
            String id = String.valueOf(u.get("id"));
            InfraState s = link.infra(id);
            if (s == null || s.code() == null || Boolean.FALSE.equals(u.get("enabled")) || faults().stream().anyMatch(f -> f.infraId.equals(id))) continue;
            InfraFault f = new InfraFault();
            f.no = ++last;
            f.infraId = id;
            f.name = String.valueOf(u.get("name"));
            f.code = s.code();
            f.log = s.log();
            f.at = now;
            f.authority = true;
            all.put(f.no, f);
            event(f, "infraFault", WARN, "관제 경고: 이동형 인프라 " + f.name + " 장애 (" + f.code + "). 이 구역의 교통 정보가 끊김. 최대 권한을 줌");
        }
        for (InfraFault f : faults()) {
            InfraState s = link.infra(f.infraId);
            if (!units.containsKey(f.infraId)) close(f, "설정에서 빠져 처리를 끝냄");
            else follow(f, s);
        }
    }

    /** 장치의 답을 적고, 고쳐졌으면 끝낸다. */
    private void follow(InfraFault f, InfraState s) {
        if (f.restartAskedAt != null) {
            boolean late = !f.restartAskedAt.plus(RESTART).isAfter(now);
            if (s != null && s.restarted() != null || late) {
                f.restarted = s != null && Boolean.TRUE.equals(s.restarted()) && s.code() == null;
                f.restartAskedAt = null;
                event(f, "infraRestarted", f.restarted ? INFO : ALERT, f.name + " 원격 재기동 " + (f.restarted ? "성공" : (late ? "결과가 오지 않음" : "실패") + ". 현장 출동 필요"));
            }
        }
        if (f.dispatchAskedAt != null && f.dispatchedAt == null) {
            if (s != null && s.manual()) {
                f.dispatchedAt = now;
                f.workerToken = Mission.newToken();
                event(f, "infraDispatched", INFO, f.worker + "에게 " + f.name + " 출동을 지시함");
            } else if (!f.unanswered && !f.dispatchAskedAt.plus(ALLOW).isAfter(now)) {
                f.unanswered = true;
                event(f, "infraUnanswered", ALERT, f.name + "가 현장 조작을 허용했다는 답을 하지 않아 출동을 지시하지 못함. 답이 오면 지시합니다");
            }
        }
        if (Boolean.TRUE.equals(f.fixed) && s != null && s.code() != null && !f.workDoneAt.plus(ALLOW).isAfter(now)) {
            f.fixed = false;
            event(f, "infraStillFaulty", ALERT, f.name + "을 고쳤다고 했지만 장애 신호가 남아 있음. 다시 재기동하거나 출동해야 함");
        }
        boolean released = s != null && !s.manual();
        if (s != null && s.code() == null && released && !f.isWorking() && f.restartAskedAt == null) close(f, "정상 작동을 확인함. 교통 정보가 다시 들어옴");
    }

    private void close(InfraFault f, String text) {
        f.closedAt = now;
        event(f, "infraClosed", INFO, f.name + " " + text + (f.authority ? ". 최대 권한을 거둠" : ""));
        f.authority = false;
    }

    private InfraFault find(int no) {
        InfraFault f = all.get(no);
        if (f == null || f.isClosed()) throw new IllegalArgumentException("이미 끝났거나 없는 장애입니다");
        return f;
    }

    /** @param text 출동이면 현장요원의 이름, 조치 결과면 그 내용 */
    public void intervene(int no, String action, String text) {
        InfraFault f = find(no);
        switch (action) {
            case "restart" -> restart(f);
            case "dispatch" -> dispatch(f, text);
            case "done" -> workDone(f, true, text);
            case "exclude" -> workDone(f, false, text);
            default -> throw new IllegalArgumentException("없는 명령: " + action);
        }
    }

    private void restart(InfraFault f) {
        if (f.restartAskedAt != null) throw new IllegalArgumentException("재기동 결과를 기다리는 중입니다");
        if (f.isWorking()) throw new IllegalArgumentException("현장요원이 다루고 있어 원격으로 재기동할 수 없습니다");
        f.authority = true;
        f.restartAskedAt = now;
        f.restarted = null;
        event(f, "infraRestart", INFO, f.name + " 원격 하드웨어 재기동 요청");
        link.command(f.infraId, InfraCommand.RESTART);
    }

    private void dispatch(InfraFault f, String worker) {
        if (worker == null || worker.isBlank() || worker.length() > 40) throw new IllegalArgumentException("보낼 현장요원의 이름을 40자 안으로 넣어 주세요");
        if (f.isWorking()) throw new IllegalArgumentException("이미 " + f.worker + "에게 출동을 요청했습니다");
        if (f.restartAskedAt != null) throw new IllegalArgumentException("재기동 결과를 기다리는 중입니다");
        f.authority = true;
        f.worker = worker.strip();
        f.dispatchAskedAt = now;
        f.dispatchedAt = f.workDoneAt = null; // 고치지 못해 다시 보내는 것일 수 있다
        f.workerToken = f.report = null;
        f.fixed = null;
        f.unanswered = false;
        event(f, "infraDispatchAsked", INFO, f.name + " 현장 출동 요청 (" + f.worker + ")");
        link.command(f.infraId, InfraCommand.ALLOW_MANUAL);
    }

    private void workDone(InfraFault f, boolean fixed, String report) {
        if (f.dispatchedAt == null) throw new IllegalArgumentException("먼저 현장 출동을 지시해야 합니다");
        if (f.workDoneAt != null) throw new IllegalArgumentException("이미 조치 결과를 알렸습니다");
        String text = report == null ? "" : report.strip();
        f.report = text.substring(0, Math.min(500, text.length()));
        f.workDoneAt = now;
        f.fixed = fixed;
        f.authority = false;
        link.command(f.infraId, InfraCommand.END_MANUAL);
        event(f, "infraWorkDone", fixed ? INFO : ALERT, f.name + " 조치 결과 (" + f.worker + "): " + (fixed ? "고침" : "고치지 못함") + (f.report.isEmpty() ? "" : ", " + f.report) + ". 최대 권한을 거둠");
    }

    private void event(InfraFault f, String type, EventLog.Level level, String text) {
        events.add(type, level, null, null, f.infraId, text);
        dirty.add(f);
    }
}
