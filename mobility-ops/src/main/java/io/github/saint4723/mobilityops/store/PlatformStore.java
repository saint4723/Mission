package io.github.saint4723.mobilityops.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Mission;
import tools.jackson.databind.json.JsonMapper;

/** 임무, 차량 상태, 시계를 저장하고 서버를 켤 때 되살린다. */
@Component
public class PlatformStore {
    public record Clock(int run, Instant now, double speed, boolean paused) {}

    private final JdbcTemplate db;
    private final JsonMapper json;

    public PlatformStore(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    public Optional<Clock> clock() {
        return db.query("select run, now_at, speed, paused from platform_clock",
                (r, i) -> new Clock(r.getInt(1), r.getTimestamp(2).toInstant(), r.getDouble(3), r.getBoolean(4))).stream().findFirst();
    }

    public void save(Clock c) {
        db.update("""
                insert into platform_clock (id, run, now_at, speed, paused) values (1, ?, ?, ?, ?)
                on conflict (id) do update set run = excluded.run, now_at = excluded.now_at, speed = excluded.speed, paused = excluded.paused""",
                c.run(), Timestamp.from(c.now()), c.speed(), c.paused());
    }

    public List<Mission> missions(int run) {
        return db.query("select data from mission where run = ? order by start_at, id", (r, i) -> json.readValue(r.getString(1), Mission.class), run);
    }

    /** 이번 실행에서 받은 배송 요청(delivery)이나 호출(call) 수 */
    public int requests(int run, String kind) {
        return db.queryForObject("select count(*) from mission where run = ? and data -> ? is not null", Integer.class, run, kind);
    }

    public void save(Mission m) {
        db.update("""
                insert into mission (id, run, service_id, state, start_at, data) values (?, ?, ?, ?, ?, ?::jsonb)
                on conflict (id) do update set state = excluded.state, data = excluded.data, updated_at = now()""",
                m.id, m.run, m.serviceId, m.state.name(), Timestamp.from(m.startAt), json.writeValueAsString(m));
    }

    /** 중지한 서비스와 중지한 때 */
    public Map<String, Instant> stops(int run) {
        Map<String, Instant> out = new HashMap<>();
        db.query("select service_id, stopped_at from service_stop where run = ?", r -> {
            out.put(r.getString(1), r.getTimestamp(2).toInstant());
        }, run);
        return out;
    }

    public void stop(int run, String serviceId, Instant at) {
        db.update("insert into service_stop (run, service_id, stopped_at) values (?, ?, ?) on conflict do nothing", run, serviceId, Timestamp.from(at));
    }

    public void start(int run, String serviceId) {
        db.update("delete from service_stop where run = ? and service_id = ?", run, serviceId);
    }

    public List<VehicleState> vehicles() {
        return db.query("select data from vehicle_state", (r, i) -> json.readValue(r.getString(1), VehicleState.class));
    }

    public void saveVehicles(Collection<VehicleState> states) {
        db.batchUpdate("insert into vehicle_state (agent_id, data) values (?, ?::jsonb) on conflict (agent_id) do update set data = excluded.data", states, 200,
                (ps, s) -> {
                    ps.setString(1, s.agentId());
                    ps.setString(2, json.writeValueAsString(s));
                });
    }

    public void clearVehicles() {
        db.update("delete from vehicle_state");
    }
}
