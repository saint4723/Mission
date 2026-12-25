package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.ALERT;
import static io.github.saint4723.mobilityops.event.EventLog.Level.INFO;
import static io.github.saint4723.mobilityops.event.EventLog.Level.WARN;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.engine.MissionEngine.Doors;
import io.github.saint4723.mobilityops.engine.MissionEngine.RunStatus;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.FleetRegistry;
import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Contact;
import io.github.saint4723.mobilityops.mission.Mission.Contact.Phase;
import io.github.saint4723.mobilityops.mission.Mission.Ride;
import io.github.saint4723.mobilityops.mission.Mission.Task;
import io.github.saint4723.mobilityops.mission.Mission.TaskState;
import io.github.saint4723.mobilityops.mission.Mission.Trip;
import io.github.saint4723.mobilityops.mission.Mission.TripState;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner.Visit;

/**
 * 연계 배송의 간선을 고정노선 운행편으로 나르는 일. 운행편은 화물이나 로봇을 기다리지 않으므로, 적재함이 닫히기 전에 끝나지 않으면 다음 편으로 다시 잡는다.
 * 싣고 내리는 것을 확정해도 출발에는 영향을 주지 않는다.
 */
final class Rides {
    /** 화물이나 로봇이 이만큼 먼저 거점에 있게 한다. 보관함에서는 현장요원이 꺼내는 시간이 더 든다 */
    private static final Duration MARGIN = Duration.ofMinutes(2), LOCKER_MARGIN = Duration.ofMinutes(5);
    /** 적재함이 닫히기 이만큼 전부터 현장요원이 보관함에서 꺼낸다 */
    private static final Duration TAKE_OUT = Duration.ofMinutes(10);
    /** 로봇이 타거나 내리는 데 필요한 정차 시간(초) */
    private static final int BOARDING_SEC = 75;
    /** 어림에 쓰는, 문이 열린 뒤 싣고 내리는 시간과 문을 닫기 시작하는 것이 출발보다 앞서는 시간 */
    private static final Duration HANDS = Duration.ofSeconds(30), CLOSE_BEFORE = Duration.ofSeconds(15);
    private static final Duration CHECK = Duration.ofSeconds(30);

    private final MissionEngine engine;
    private final FleetRegistry fleet;
    private final VehicleLink link;

    Rides(MissionEngine engine, FleetRegistry fleet, VehicleLink link) {
        this.engine = engine;
        this.fleet = fleet;
        this.link = link;
    }

    static Task load(Mission m) {
        return m.tasks.stream().filter(t -> t.ride).findFirst().orElseThrow();
    }

    static Task unload(Mission m) {
        return m.tasks.stream().filter(t -> t.ride).reduce((a, b) -> b).orElseThrow();
    }

    /** 이 운행편의 일과 함께 하는 로봇의 태스크. 로봇이 타는 방식이 아니면 null */
    private static Task rider(Mission m, Task ride) {
        return m.tasks.stream().filter(t -> t.syncWith.contains(ride.id)).findFirst().orElse(null);
    }

    private static boolean robot(Mission m) {
        return "robotBoarding".equals(m.relay.method);
    }

    private static String contact(Task t) {
        return "hub-" + t.id;
    }

    /** 물품 태그 */
    static String tag(Mission m) {
        return "L" + m.delivery.no;
    }

    private static String cargo(Mission m) {
        return robot(m) ? "로봇" : "물품 " + tag(m);
    }

    private static Instant later(Instant a, Instant b) {
        return b == null || a.isAfter(b) ? a : b;
    }

    // ---------- 운행편 정하기 ----------

    /** 운행편이 하는 태스크마다 끝날 시각 */
    Map<String, Instant> times(Mission m) {
        Ride r = m.relay.ride;
        Map<String, Instant> out = new HashMap<>();
        if (r == null || r.key == null) return out;
        Duration hands = robot(m) ? Duration.ZERO : HANDS;
        out.put(load(m).id, arrives(r.key, r.board, null).plus(hands));
        out.put(unload(m).id, arrives(r.outKey, r.alight, r.arrives).plus(hands));
        return out;
    }

    /** 운행편이 이 정류장에 닿을 때. 아직 어림할 수 없으면 시각표의 시각 */
    private Instant arrives(String key, int visit, Instant planned) {
        Instant at = engine.arrival(key, visit);
        if (at != null) return at;
        RunStatus s = engine.run(key);
        return s != null && visit < s.trip().visits.size() ? s.trip().visits.get(visit).arrive() : planned == null ? Instant.EPOCH : planned;
    }

    /** 적재함이 닫히기 시작할 때 */
    private Instant closes(String key, Visit v) {
        return later(v.depart(), engine.arrival(key, v.no())).minus(CLOSE_BEFORE);
    }

    /** 화물이나 로봇이 싣는 거점에 와 있을 때. 어림할 수 없으면 null */
    private static Instant ready(Mission m, Map<String, Instant> ends) {
        Task before = robot(m) ? rider(m, load(m)) : load(m);
        Instant at = Instant.EPOCH;
        for (String id : before.after) {
            if (m.task(id).state == TaskState.COMPLETED) continue;
            if (ends.get(id) == null) return null;
            at = later(ends.get(id), at);
        }
        if (at == Instant.EPOCH) return at;
        return at.plus(m.relay.cell != null ? LOCKER_MARGIN : MARGIN);
    }

    /**
     * 화물이 거점에 닿은 뒤에 떠나는 운행편 가운데 가장 먼저 닿는 것을 잡는다.
     *
     * @param ends 태스크마다 끝날 시각
     * @return 탈 운행편이 없으면 그 까닭. 잡았으면 null
     */
    String book(Mission m, Map<String, Instant> ends, Instant now, ConfigSnapshot config) {
        Ride r = m.relay.ride;
        Instant ready = ready(m, ends);
        if (ready == null) return "거점에 언제 닿을지 어림할 수 없어 잡지 못함";
        ready = later(ready, now);
        String from = stop(config, m, 0), to = stop(config, m, 1);
        Trip best = null;
        Visit in = null, out = null;
        for (Mission o : engine.missions()) {
            if (o.state.isFinal() || !r.services.contains(o.serviceId)) continue;
            for (Trip x : o.trips) {
                if (x.released || x.key == null || x.state != TripState.PLANNED && x.state != TripState.RUNNING) continue;
                RunStatus s = engine.run(x.key);
                if (s == null || s.trip() != x) continue;
                for (Visit a : x.visits) {
                    if (!a.stopId().equals(from) || a.depart() == null || !closes(x.key, a).isAfter(ready) || engine.doors(x.key, a.no()) == Doors.CLOSED || !roomy(m, x.key, a)) continue;
                    Visit b = x.visits.stream().filter(v -> v.no() > a.no() && v.stopId().equals(to) && roomy(m, x.key, v)).findFirst().orElse(null);
                    if (b == null || out != null && !b.arrive().isBefore(out.arrive()) || !onDuty(config, m, a.arrive(), b.arrive()) || !carries(m, o, x)) continue;
                    best = x;
                    in = a;
                    out = b;
                }
            }
        }
        if (best == null) {
            r.key = r.outKey = r.name = null;
            return "거점에 닿은 뒤에 " + (robot(m) ? "로봇을 태울" : "물품을 실을") + " 수 있는 편이 없음";
        }
        r.key = r.outKey = best.key;
        r.board = in.no();
        r.alight = out.no();
        r.departs = in.depart();
        r.arrives = out.arrive();
        r.name = MissionEngine.hm(in.depart()) + " " + in.name() + " 출발편";
        r.bay = bay(m, best.key);
        r.told = false;
        return null;
    }

    private static String stop(ConfigSnapshot config, Mission m, int hub) {
        Map<String, Object> h = config.relayHubs().get(m.relay.hubs.get(hub).id());
        return h == null ? null : Docs.str(h, "stop");
    }

    /** 로봇이 타고 내릴 만큼 머무르는 정류장인지 */
    private boolean roomy(Mission m, String key, Visit v) {
        return !robot(m) || engine.dwell(key, v.no()) >= BOARDING_SEC;
    }

    private static boolean onDuty(ConfigSnapshot config, Mission m, Instant in, Instant out) {
        return robot(m) || ConfigSnapshot.within(load(m).staffHours, in) && ConfigSnapshot.within(unload(m).staffHours, out);
    }

    /** 이 운행편의 차량이 이 화물이나 로봇을 더 실을 수 있는지. 차량이 정해지지 않았으면 맡을 수 있는 차량이 모두 실을 수 있어야 한다 */
    private boolean carries(Mission m, Mission run, Trip x) {
        List<Mission> others = on(m, x.key);
        if (robot(m) && others.stream().anyMatch(Rides::robot)) return false; // 운행편마다 로봇 한 대
        double kg = m.delivery.weightKg + others.stream().filter(o -> !robot(o)).mapToDouble(o -> o.delivery.weightKg).sum();
        for (String id : x.agentId == null ? run.allowedAgents : List.of(x.agentId)) {
            Agent a = fleet.agent(id);
            if (a == null) return false;
            if (robot(m)) {
                if (!a.capabilities().contains("robot.carry")) return false;
                continue;
            }
            Agent.Cargo c = a.cargo();
            if (c == null || !a.capabilities().contains("cargo.carry") || kg > c.maxWeightKg() || !c.sizes().contains(m.delivery.size) || !c.temperatures().contains(m.delivery.temperature)) return false;
        }
        return true;
    }

    /** 이 운행편에 싣기로 했거나 실려 있는 다른 연계 배송 */
    private List<Mission> on(Mission m, String key) {
        return engine.missions().stream().filter(o -> o != m && !o.state.isFinal() && o.relay != null && o.relay.ride != null && !unload(o).state.isFinal() && (key.equals(o.relay.ride.key) || key.equals(o.relay.ride.outKey))).toList();
    }

    private int bay(Mission m, String key) {
        List<Integer> used = on(m, key).stream().map(o -> o.relay.ride.bay).toList();
        int n = 1;
        while (used.contains(n)) n++;
        return n;
    }

    // ---------- 진행 ----------

    /** 운행편이 지금 이 태스크를 할 정류장에 서서 문을 열고 있으면 그 PBV. 아니면 null */
    String here(Mission m, Task t) {
        Ride r = m.relay.ride;
        boolean in = t == load(m);
        String key = in ? r.key : r.outKey;
        if (key == null || !in && r.agentId == null || engine.doors(key, in ? r.board : r.alight) != Doors.OPEN) return null;
        String at = engine.run(key).trip().agentId;
        return in || at.equals(r.agentId) ? at : null;
    }

    void tick(Mission m, ConfigSnapshot config, Instant now) {
        Ride r = m.relay.ride;
        Task load = load(m), unload = unload(m);
        if (unload.state.isFinal() || load.state == TaskState.FAILED || m.delivery.returning || m.tasks.getFirst().agentId == null) return;
        if (r.agentId == null) {
            if (load.state == TaskState.WAITING && !m.held) board(m, load, config, now);
        } else if (r.trouble == null) {
            carry(m, unload, config, now);
        }
    }

    private void board(Mission m, Task load, ConfigSnapshot config, Instant now) {
        Ride r = m.relay.ride;
        Task rider = rider(m, load);
        if (rider != null && rider.state == TaskState.COMPLETED) {
            boarded(m, load, m.relay.ridingIn, now);
            return;
        }
        if (r.trouble != null) return;
        if (r.key == null) {
            rebook(m, null, config, now);
            return;
        }
        RunStatus s = engine.run(r.key);
        boolean gone = s == null || s.trip().state != TripState.PLANNED && s.trip().state != TripState.RUNNING;
        Doors doors = gone ? Doors.CLOSED : engine.doors(r.key, r.board);
        boolean there = (rider != null ? rider : load).after.stream().allMatch(id -> m.task(id).state == TaskState.COMPLETED);
        if (doors == Doors.CLOSED) {
            if (rider == null && m.contacts.get(contact(load)).phase == Phase.DECLARED) {
                trouble(m, "현장요원은 " + cargo(m) + "을(를) " + s.trip().agentId + "에 실었다고 알렸지만 차량이 감지하지 못한 채 떠남", now);
                return;
            }
            if (rider != null && !rider.state.isFinal() && rider.state != TaskState.WAITING) engine.rewind(rider);
            rebook(m, gone ? r.name + "이 운행하지 않게 되어" : "적재함이 닫히기 전까지 " + (robot(m) ? "로봇이 타지" : "싣지") + " 못해", config, now);
            return;
        }
        if (m.relay.cell != null && there && !m.contacts.containsKey(Lockers.HUB_OUT) && now.isAfter(r.departs.minus(TAKE_OUT))) {
            m.contacts.put(Lockers.HUB_OUT, Contact.of("현장요원", true, "pin"));
            engine.dirty().add(m);
            engine.event("staffTask", INFO, m, load, null, m.title + ": " + r.name + "에 싣도록 현장요원이 " + m.relay.cell.place() + "의 화물을 꺼내야 함");
        }
        boolean out = m.relay.cell == null || m.contacts.containsKey(Lockers.HUB_OUT) && m.contacts.get(Lockers.HUB_OUT).phase == Phase.DONE;
        if (rider == null && doors == Doors.OPEN && there && out) {
            if (handle(m, load, s.trip().agentId, true, now)) boarded(m, load, s.trip().agentId, now);
            return;
        }
        if (there || r.checkAt != null && now.isBefore(r.checkAt)) return;
        r.checkAt = now.plus(CHECK);
        Instant ready = ready(m, engine.forecast(m));
        if (ready != null && !closes(r.key, s.trip().visits.get(r.board)).isAfter(ready.minus(MARGIN))) rebook(m, r.name + "에 맞춰 거점에 닿을 수 없어", config, now);
    }

    private void boarded(Mission m, Task load, String pbv, Instant now) {
        Ride r = m.relay.ride;
        r.agentId = pbv;
        load.state = TaskState.COMPLETED;
        load.endedAt = now;
        engine.dirty().add(m);
        if (!robot(m)) {
            m.relay.heldAt = pbv + "의 " + r.bay + "번 구획";
            engine.event("parcelLoaded", INFO, m, load, pbv, m.title + ": 현장요원이 " + r.name + " (" + pbv + ")의 " + r.bay + "번 구획에 화물을 실음");
        }
        engine.tell(m, load, "물품이 " + pbv + "에 실려 " + m.relay.hubs.getLast().name() + "(으)로 이동 중");
    }

    private void carry(Mission m, Task unload, ConfigSnapshot config, Instant now) {
        Ride r = m.relay.ride;
        Task rider = rider(m, unload);
        if (rider != null && rider.state == TaskState.COMPLETED) {
            unloaded(m, unload, now);
            return;
        }
        RunStatus s = engine.run(r.outKey);
        if (s == null || s.trip().state == TripState.CANCELLED || s.trip().state == TripState.INTERRUPTED || !r.agentId.equals(s.trip().agentId)) {
            trouble(m, r.agentId + "가 운행을 마치지 못해 " + cargo(m) + "이(가) 그 차량에 남아 있음", now);
            return;
        }
        Doors doors = engine.doors(r.outKey, r.alight);
        if (doors == Doors.OPEN && rider == null) {
            if (handle(m, unload, r.agentId, false, now)) unloaded(m, unload, now);
        } else if (doors == Doors.CLOSED) {
            if (rider == null && m.contacts.get(contact(unload)).phase == Phase.DECLARED) {
                trouble(m, "현장요원은 " + r.agentId + "에서 " + cargo(m) + "을(를) 꺼냈다고 알렸지만 차량이 감지하지 못한 채 떠남", now);
                return;
            }
            if (rider != null && rider.state != TaskState.WAITING) engine.rewind(rider);
            String why = "적재함이 닫히기 전까지 " + (robot(m) ? "로봇이 내리지" : "꺼내지") + " 못함";
            if (!nextStop(m, unload, config)) {
                trouble(m, why + ". " + r.agentId + "가 오늘 " + m.relay.hubs.getLast().name() + "에 다시 서지 않음", now);
                return;
            }
            engine.event("rideOverrun", WARN, m, unload, r.agentId, m.title + ": " + why + ". " + r.agentId + "가 다시 서는 " + MissionEngine.hm(r.arrives) + "에 내림");
            engine.tell(m, unload, "물품을 내리지 못하고 지나쳐 " + MissionEngine.hm(r.arrives) + "에 다시 내립니다");
        }
    }

    /** 싣고 있는 PBV가 내릴 정류장에 다시 서는 때를 찾는다. */
    private boolean nextStop(Mission m, Task unload, ConfigSnapshot config) {
        Ride r = m.relay.ride;
        String to = stop(config, m, 1);
        Trip best = null;
        Visit out = null;
        for (Mission o : engine.missions()) {
            if (o.state.isFinal()) continue;
            for (Trip x : o.trips) {
                if (x.released || x.key == null || !r.agentId.equals(x.agentId) || x.state != TripState.PLANNED && x.state != TripState.RUNNING) continue;
                for (Visit v : x.visits) {
                    if (!v.stopId().equals(to) || !roomy(m, x.key, v) || engine.doors(x.key, v.no()) == Doors.CLOSED || out != null && !v.arrive().isBefore(out.arrive())) continue;
                    best = x;
                    out = v;
                }
            }
        }
        if (best == null) return false;
        reset(m, unload);
        r.outKey = best.key;
        r.alight = out.no();
        r.arrives = out.arrive();
        engine.dirty().add(m);
        return true;
    }

    private void unloaded(Mission m, Task unload, Instant now) {
        Ride r = m.relay.ride;
        String pbv = r.agentId, hub = m.relay.hubs.getLast().name();
        r.agentId = null;
        unload.state = TaskState.COMPLETED;
        unload.endedAt = now;
        engine.dirty().add(m);
        if (robot(m)) return;
        m.relay.heldAt = hub;
        engine.event("parcelAtHub", INFO, m, unload, pbv, m.title + ": 현장요원이 " + pbv + "에서 화물을 꺼냄 (" + hub + ")");
        boolean waiting = m.tasks.stream().anyMatch(t -> unload.id.equals(t.arriveWith) && t.state != TaskState.COMPLETED);
        if (waiting) engine.event("parcelKept", INFO, m, unload, null, m.title + ": 받아 갈 로봇이 올 때까지 현장요원이 " + hub + "에 보관함");
    }

    /** 현장요원이 싣거나 꺼낸다. 선언과 차량이 감지한 것이 맞아 인계가 확정되면 true */
    private boolean handle(Mission m, Task t, String pbv, boolean in, Instant now) {
        String key = contact(t), id = m.id + "/" + key;
        Contact c = m.contacts.get(key);
        Ride r = m.relay.ride;
        VehicleState.Contact got = link.cargoReport(id);
        if (got == null) { // 처음이거나 서버를 다시 켰다
            boolean first = c.arrivedAt == null;
            c.restart();
            link.cargo(new VehicleLink.Cargo(id, pbv, tag(m), r.bay, in));
            c.arrivedAt = c.openedAt = now;
            engine.phase(m, c, Phase.OPEN);
            if (first) engine.event("freightArrived", INFO, m, t, pbv, "현장요원 알림: " + pbv + "가 " + m.relay.hubs.get(in ? 0 : 1).name() + "에 도착. " + r.bay + "번 구획에" + (in ? " 물품 " + tag(m) + "을 실어 주세요" : "서 물품 " + tag(m) + "을 꺼내 주세요"));
            return false;
        }
        if (c.phase == Phase.OPEN && got.declaredBy() != null) engine.declare(m, c, got.declaredBy());
        if (c.phase != Phase.DECLARED) return false;
        c.observed = got.observed();
        if (Boolean.FALSE.equals(c.observed)) {
            if (!c.told) {
                c.told = true;
                engine.dirty().add(m);
                engine.event("handoverMismatch", WARN, m, t, pbv, "현장요원 알림: " + pbv + "의 " + r.bay + "번 구획에서 감지한 것이 물품 " + tag(m) + "을 " + (in ? "실었다" : "꺼냈다") + "는 것과 맞지 않습니다. 떠나기 전에 확인해 주세요");
            }
            return false;
        }
        c.confirmedAt = now;
        link.forgetCargo(id);
        engine.event("handoverConfirmed", INFO, m, t, pbv, m.title + ": 현장요원 인계 확정 (" + c.declaredBy + (c.observed == null ? ", 감지 장치 없음)" : ", 감지됨)"));
        engine.leaveContact(m, t, c);
        return true;
    }

    private void reset(Mission m, Task t) {
        Contact c = m.contacts.get(contact(t));
        if (c == null) return;
        link.forgetCargo(m.id + "/" + contact(t));
        c.anew();
    }

    /** @param why 잡아 둔 운행편을 쓰지 못하는 까닭. 잡아 둔 것이 없었으면 null */
    private void rebook(Mission m, String why, ConfigSnapshot config, Instant now) {
        Ride r = m.relay.ride;
        if (why == null && r.checkAt != null && now.isBefore(r.checkAt)) return;
        r.checkAt = now.plus(CHECK);
        engine.dirty().add(m);
        reset(m, load(m));
        String old = r.key;
        if (why != null) r.key = null;
        String none = book(m, engine.forecast(m), now, config);
        if (none == null) {
            engine.event("rideChanged", why == null ? INFO : WARN, m, load(m), null, m.title + ": " + (why == null ? "" : why + " ") + r.name + (old == null ? "을 잡음" : "으로 바꿈"));
            Instant eta = engine.eta(m);
            engine.tell(m, load(m), "물품을 " + r.name + "에 싣습니다" + (eta == null ? "" : ". 도착 예상 " + MissionEngine.hm(eta)));
        } else if (!r.told) {
            r.told = true;
            engine.event("rideMissing", ALERT, m, load(m), null, m.title + ": " + (why == null ? "" : why + " 다시 찾았지만 ") + none + ". 생기면 이어서 나름");
        }
    }

    // ---------- 사람이 정하기 ----------

    private void trouble(Mission m, String what, Instant now) {
        Ride r = m.relay.ride;
        r.trouble = what;
        engine.dirty().add(m);
        engine.event("rideTrouble", ALERT, m, r.agentId == null ? load(m) : unload(m), r.agentId, m.title + ": " + what + ". 물품이 있는 곳을 확인해 임무에서 정해 주세요");
        engine.tell(m, null, "물품의 위치를 확인하고 있습니다");
    }

    /** 물품이 있는 곳을 확인한 관제 관리자가 이어서 할 일을 정한다. */
    void settle(Mission m, String where, ConfigSnapshot config, Instant now) {
        Ride r = m.relay.ride;
        if (r == null || r.trouble == null) throw new IllegalArgumentException("확인할 물품이 없습니다");
        Task load = load(m), unload = unload(m);
        switch (where) {
            case "aboard" -> {
                RunStatus s = r.agentId != null ? null : engine.run(r.key);
                String pbv = s == null ? r.agentId : s.trip().agentId, before = r.agentId;
                r.agentId = pbv;
                if (!nextStop(m, unload, config)) {
                    r.agentId = before;
                    throw new IllegalArgumentException(pbv + "가 오늘 " + m.relay.hubs.getLast().name() + "에 서지 않아 싣고 갈 수 없습니다");
                }
                r.trouble = null;
                if (load.state != TaskState.COMPLETED) {
                    done(m, load);
                    boarded(m, load, pbv, now);
                }
            }
            case "origin" -> {
                if (robot(m)) throw new IllegalArgumentException("로봇은 도착지 거점으로 옮기거나 회수해 주세요");
                r.agentId = null;
                load.state = TaskState.WAITING;
                load.endedAt = null;
                m.relay.heldAt = m.relay.hubs.getFirst().name();
                reset(m, unload);
                r.trouble = r.key = null;
                r.checkAt = null;
                rebook(m, null, config, now);
            }
            case "arrived" -> {
                r.trouble = null;
                done(m, load);
                if (load.state != TaskState.COMPLETED) load.state = TaskState.COMPLETED;
                done(m, unload);
                Task rider = rider(m, unload);
                if (rider != null) {
                    rider.state = TaskState.COMPLETED;
                    rider.endedAt = now;
                    m.relay.ridingIn = null;
                }
                if (r.agentId == null) r.agentId = engine.run(r.key).trip().agentId;
                unloaded(m, unload, now);
            }
            case "recovered" -> {
                r.trouble = null;
                r.agentId = null;
                engine.collected(m, "현장요원", null);
            }
            default -> throw new IllegalArgumentException("없는 명령: " + where);
        }
        engine.dirty().add(m);
        engine.event("rideSettled", INFO, m, null, null, m.title + ": 관제가 " + cargo(m) + "의 위치를 확인함 (" + switch (where) {
            case "aboard" -> "PBV에 실려 있음";
            case "origin" -> "보내는 거점에 있음";
            case "arrived" -> "받는 거점에 있음";
            default -> "현장요원이 회수함";
        } + ")");
    }

    private void done(Mission m, Task t) {
        Contact c = m.contacts.get(contact(t));
        if (c == null || c.phase == Phase.DONE) return;
        link.forgetCargo(m.id + "/" + contact(t));
        c.declaredBy = "조치 결과";
        engine.leaveContact(m, t, c);
    }

    /** 임무가 끝나 쓰지 않는 일을 거둔다. */
    void drop(Mission m) {
        for (Task t : m.tasks) if (t.ride) link.forgetCargo(m.id + "/" + contact(t));
    }
}
