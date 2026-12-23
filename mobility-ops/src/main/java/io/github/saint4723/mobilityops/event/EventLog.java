package io.github.saint4723.mobilityops.event;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 이벤트 기록. 추가만 한다. 한 번의 처리에서 생긴 이벤트는 모아 두었다가 상태 저장과 같은 트랜잭션에서 쓴다. */
@Component
public class EventLog {
    public enum Level { INFO, WARN, ALERT }

    public record Event(long seq, int run, Instant at, String type, Level level, String missionId, String taskId, String agentId, String message, String actor) {}

    private static final int RECENT = 1000;

    private final JdbcTemplate db;
    private final Deque<Event> recent = new ArrayDeque<>();
    private final List<Event> pending = new ArrayList<>();
    private final List<Event> openAlerts = new ArrayList<>();
    private final List<Consumer<List<Event>>> listeners = new CopyOnWriteArrayList<>();
    private long seq;
    private int run;
    private Instant now = Instant.EPOCH;

    public EventLog(JdbcTemplate db) {
        this.db = db;
    }

    /** 서버를 켤 때 이번 실행의 기록을 읽는다. */
    public void open(int currentRun) {
        run = currentRun;
        seq = db.queryForObject("select coalesce(max(seq), 0) from event", Long.class);
        recent.clear();
        pending.clear();
        openAlerts.clear();
        db.query("select * from (select * from event where run = ? order by seq desc limit " + RECENT + ") e order by seq", EventLog::row, run).forEach(recent::add);
        openAlerts.addAll(db.query("select e.* from event e left join alert_ack a on a.event_seq = e.seq where e.run = ? and e.level = 'ALERT' and a.event_seq is null order by e.seq",
                EventLog::row, run));
    }

    private static Event row(java.sql.ResultSet r, int i) throws java.sql.SQLException {
        return new Event(r.getLong("seq"), r.getInt("run"), r.getTimestamp("at").toInstant(), r.getString("type"), Level.valueOf(r.getString("level")),
                r.getString("mission_id"), r.getString("task_id"), r.getString("agent_id"), r.getString("message"), r.getString("actor"));
    }

    public void clock(Instant t) {
        now = t;
    }

    public void add(String type, Level level, String missionId, String taskId, String agentId, String message) {
        Event e = new Event(++seq, run, now, type, level, missionId, taskId, agentId, message, actor());
        pending.add(e);
        recent.add(e);
        if (recent.size() > RECENT) recent.removeFirst();
        if (level == Level.ALERT) openAlerts.add(e);
    }

    /** 화면에서 시킨 일이면 로그인한 사람, 로그인하지 않았으면 고객. 시계가 스스로 처리하는 중이면 null */
    private static String actor() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who == null ? null : who instanceof AnonymousAuthenticationToken ? "고객" : who.getName();
    }

    public boolean dirty() {
        return !pending.isEmpty();
    }

    public void flush() {
        db.batchUpdate("insert into event (seq, run, at, type, level, mission_id, task_id, agent_id, message, actor) values (?,?,?,?,?,?,?,?,?,?)", pending, 200, (ps, e) -> {
            ps.setLong(1, e.seq());
            ps.setInt(2, e.run());
            ps.setTimestamp(3, Timestamp.from(e.at()));
            ps.setString(4, e.type());
            ps.setString(5, e.level().name());
            ps.setString(6, e.missionId());
            ps.setString(7, e.taskId());
            ps.setString(8, e.agentId());
            ps.setString(9, e.message());
            ps.setString(10, e.actor());
        });
    }

    /** flush한 내용이 커밋된 뒤에 부른다. */
    public void flushed() {
        List<Event> saved = List.copyOf(pending);
        pending.clear();
        listeners.forEach(l -> l.accept(saved));
    }

    /** 저장을 마친 이벤트를 받는다. 처리를 붙잡지 않도록 바로 돌려주어야 한다. */
    public void onSaved(Consumer<List<Event>> listener) {
        listeners.add(listener);
    }

    /** 이 요청의 고객에게 알린 것. 오래된 것은 메모리에 없으므로 DB에서 읽는다 */
    public List<Event> notices(String missionId) {
        List<Event> out = new ArrayList<>(db.query("select * from event where mission_id = ? and type = 'notice' order by seq", EventLog::row, missionId));
        pending.stream().filter(e -> "notice".equals(e.type()) && missionId.equals(e.missionId())).forEach(out::add);
        return out;
    }

    public List<Event> after(long from) {
        return recent.stream().filter(e -> e.seq() > from).toList();
    }

    public List<Event> openAlerts() {
        return List.copyOf(openAlerts);
    }

    public void ack(long eventSeq) {
        if (openAlerts.stream().noneMatch(e -> e.seq() == eventSeq)) throw new IllegalArgumentException("확인할 경고가 없습니다: " + eventSeq);
        db.update("insert into alert_ack (event_seq, actor) values (?, ?) on conflict do nothing", eventSeq, actor());
        openAlerts.removeIf(e -> e.seq() == eventSeq);
    }
}
