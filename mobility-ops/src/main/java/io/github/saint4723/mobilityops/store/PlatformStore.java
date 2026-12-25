package io.github.saint4723.mobilityops.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Incident;
import io.github.saint4723.mobilityops.mission.InfraFault;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Reservation;
import tools.jackson.databind.json.JsonMapper;

/** 임무, 차량 상태, 시계를 저장하고 서버를 켤 때 되살린다. */
@Component
public class PlatformStore {
    /** real: 실제 시각으로 관제한 것인지. started: 그때 시작해 둔 서비스 */
    public record Clock(int run, Instant now, double speed, boolean paused, boolean real, Set<String> started) {}

    private final JdbcTemplate db;
    private final JsonMapper json;

    public PlatformStore(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    public Optional<Clock> clock() {
        return db.query("select run, now_at, speed, paused, real_time, started from platform_clock",
                (r, i) -> new Clock(r.getInt(1), r.getTimestamp(2).toInstant(), r.getDouble(3), r.getBoolean(4), r.getBoolean(5), Set.of((String[]) r.getArray(6).getArray()))).stream().findFirst();
    }

    public void save(Clock c) {
        db.update("""
                insert into platform_clock (id, run, now_at, speed, paused, real_time, started) values (1, ?, ?, ?, ?, ?, ?)
                on conflict (id) do update set run = excluded.run, now_at = excluded.now_at, speed = excluded.speed, paused = excluded.paused,
                    real_time = excluded.real_time, started = excluded.started""",
                c.run(), Timestamp.from(c.now()), c.speed(), c.paused(), c.real(), c.started().toArray(String[]::new));
    }

    /** 가맹점 화면의 열쇠. 없으면 만든다 */
    public String storeKey(String serviceId, String storeId, String fresh) {
        db.update("insert into store_key (service_id, store_id, token) values (?, ?, ?) on conflict (service_id, store_id) do nothing", serviceId, storeId, fresh);
        return db.queryForObject("select token from store_key where service_id = ? and store_id = ?", String.class, serviceId, storeId);
    }

    /** 가맹점이 노선 승객에게 보이려고 올린 상품 소개. 없으면 null */
    public String storeAd(String serviceId, String storeId) {
        return db.queryForObject("select ad from store_key where service_id = ? and store_id = ?", String.class, serviceId, storeId);
    }

    public void storeAd(String serviceId, String storeId, String text) {
        db.update("update store_key set ad = ? where service_id = ? and store_id = ?", text, serviceId, storeId);
    }

    /** 끝나지 않은 임무와, since부터 시작한 임무 */
    public List<Mission> missions(int run, Instant since) {
        return db.query("select data from mission where run = ? and (start_at >= ? or state not in ('COMPLETED', 'FAILED', 'CANCELLED')) order by start_at, id",
                (r, i) -> json.readValue(r.getString(1), Mission.class), run, Timestamp.from(since));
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

    /** 아직 끝나지 않은 장애와 이상 상황 */
    public List<Incident> incidents(int run) {
        return db.query("select data from incident where run = ? and not closed order by no", (r, i) -> json.readValue(r.getString(1), Incident.class), run);
    }

    public int lastIncident(int run) {
        return db.queryForObject("select coalesce(max(no), 0) from incident where run = ?", Integer.class, run);
    }

    public void save(int run, Incident i) {
        db.update("""
                insert into incident (run, no, closed, data) values (?, ?, ?, ?::jsonb)
                on conflict (run, no) do update set closed = excluded.closed, data = excluded.data""", run, i.no, i.isClosed(), json.writeValueAsString(i));
    }

    /** 아직 끝나지 않은 이동형 인프라의 장애 */
    public List<InfraFault> infraFaults(int run) {
        return db.query("select data from infra_fault where run = ? and not closed order by no", (r, i) -> json.readValue(r.getString(1), InfraFault.class), run);
    }

    public int lastInfraFault(int run) {
        return db.queryForObject("select coalesce(max(no), 0) from infra_fault where run = ?", Integer.class, run);
    }

    public void save(int run, InfraFault f) {
        db.update("""
                insert into infra_fault (run, no, closed, data) values (?, ?, ?, ?::jsonb)
                on conflict (run, no) do update set closed = excluded.closed, data = excluded.data""", run, f.no, f.isClosed(), json.writeValueAsString(f));
    }

    /** since 뒤에 떠나는 운행편이 있는 좌석 예약 */
    public List<Reservation> reservations(int run, Instant since) {
        return db.query("select data from reservation where run = ? and last_at >= ? order by no", (r, i) -> json.readValue(r.getString(1), Reservation.class), run, Timestamp.from(since));
    }

    public int lastReservation(int run) {
        return db.queryForObject("select coalesce(max(no), 0) from reservation where run = ?", Integer.class, run);
    }

    public void save(int run, Reservation v) {
        db.update("""
                insert into reservation (run, no, last_at, data) values (?, ?, ?, ?::jsonb)
                on conflict (run, no) do update set last_at = excluded.last_at, data = excluded.data""", run, v.no, Timestamp.from(v.lastAt()), json.writeValueAsString(v));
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
