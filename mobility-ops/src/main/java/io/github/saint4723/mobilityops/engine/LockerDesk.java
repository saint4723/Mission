package io.github.saint4723.mobilityops.engine;

import static io.github.saint4723.mobilityops.event.EventLog.Level.*;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.saint4723.mobilityops.assign.Planner;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.link.LockerLink;
import io.github.saint4723.mobilityops.link.Order;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.link.VehicleLink;
import io.github.saint4723.mobilityops.link.VehicleState;
import io.github.saint4723.mobilityops.mission.Lockers;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.mission.Mission.Cell;
import io.github.saint4723.mobilityops.mission.Mission.Contact;
import io.github.saint4723.mobilityops.mission.Mission.Contact.Phase;
import io.github.saint4723.mobilityops.mission.Mission.Delivery;
import io.github.saint4723.mobilityops.mission.Mission.Result;
import io.github.saint4723.mobilityops.mission.Mission.Task;

/** 사람이 무인보관함에 물품을 넣고 꺼내는 일. 코드 확인 → 개방 명령 → 선언 → 실증 대조 → 인계 확정 → 폐쇄 명령의 차례는 차량의 접점과 같다. */
final class LockerDesk {
    /** 칸을 잡고 이만큼 안에 넣지 않으면 요청을 끝낸다 */
    static final Duration DEPOSIT_LIMIT = Duration.ofMinutes(60);
    private static final int KEEP_HOURS = 24;
    /** 꺼낼 시간이 이만큼 남으면 한 번 더 알린다 */
    private static final Duration REMIND = Duration.ofHours(1);

    private final MissionEngine engine;
    private final LockerLink link;
    private final VehicleLink vehicles;
    private final Planner planner;
    private Instant now;

    LockerDesk(MissionEngine engine, LockerLink link, VehicleLink vehicles, Planner planner) {
        this.planner = planner;
        this.engine = engine;
        this.vehicles = vehicles;
        this.link = link;
    }

    /** 끝나지 않은 임무가 잡은 칸과, 연결된 보관함 */
    Lockers.Ledger ledger(Iterable<Mission> missions) {
        Set<String> used = new LinkedHashSet<>();
        for (Mission m : missions) {
            if (m.state.isFinal()) continue;
            if (m.delivery != null) m.delivery.cells().forEach(c -> used.add(c.key()));
            if (m.relay != null && m.relay.cell != null && m.tasks.stream().anyMatch(t -> t.templateTask.equals("trunk-load") && !t.state.isFinal())
                    && (m.contacts.get(Lockers.HUB_OUT) == null || m.contacts.get(Lockers.HUB_OUT).phase != Phase.DONE)) used.add(m.relay.cell.key());
        }
        return new Lockers.Ledger(used, link::linked, planner);
    }

    private static String access(Mission m, String key) {
        return m.id + "/" + key;
    }

    /** 접점이 쓰는 칸 */
    private static Cell cell(Mission m, String key) {
        Delivery d = m.delivery;
        return switch (key) {
            case Lockers.DEPOSIT, Lockers.TO_ROBOT -> d.from;
            case Lockers.COLLECT -> d.to;
            case Lockers.HUB_OUT -> m.relay.cell;
            case Lockers.FROM_ROBOT -> m.relay != null ? m.relay.cell : d.returning ? d.back : d.to;
            default -> d.back != null ? d.back : d.to != null && d.to.keepUntil != null ? d.to : d.from; // 화물이 마지막으로 들어간 칸
        };
    }

    /** 보관함에서 사람이 할 일이 남았는지 */
    static boolean open(Mission m) {
        return m.delivery != null && Lockers.DESK.stream().map(m.contacts::get).anyMatch(c -> c != null && c.phase != Phase.DONE);
    }

    /** 보내는 분이 아직 칸에 넣지 않았는지 */
    static boolean awaitingDeposit(Mission m) {
        Contact c = m.contacts.get(Lockers.DEPOSIT);
        return c != null && c.phase != Phase.DONE;
    }

    void tick(Mission m, ConfigSnapshot config, Instant t) {
        now = t;
        if (m.delivery == null || m.held) return;
        for (String key : Lockers.DESK) {
            Contact c = m.contacts.get(key);
            if (c != null && c.phase != Phase.DONE) use(m, key, c, cell(m, key));
        }
        limits(m);
    }

    private void use(Mission m, String key, Contact c, Cell cell) {
        String id = access(m, key);
        VehicleState.Contact r = link.report(id);
        if (r == null) { // 처음이거나 서버를 다시 켰다
            c.restart();
            link.expect(new LockerLink.Access(id, cell.locker, cell.no, Order.Proof.of(c.method, id + "/", c.code)));
            engine.dirty().add(m);
            return;
        }
        String at = m.title + ": " + c.who + ", " + cell.place();
        if (r.wrong() > c.wrong) {
            c.wrong = r.wrong();
            engine.dirty().add(m);
            engine.event("authFailed", WARN, m, null, null, at + "의 코드가 맞지 않음 (" + c.wrong + "번째)");
        }
        if (c.phase == Phase.WAITING && r.authenticated()) {
            engine.phase(m, c, Phase.OPENING);
            engine.event("authenticated", INFO, m, null, null, at + " 확인, 개방 명령");
            link.command(id, LockerLink.Command.OPEN);
        }
        if (c.phase == Phase.OPENING && r.open()) {
            c.openedAt = now;
            engine.phase(m, c, Phase.OPEN);
        }
        if (c.phase == Phase.OPEN && r.declaredBy() != null) engine.declare(m, c, r.declaredBy());
        if (c.phase == Phase.OPEN) unsettled(m, c, c.openedAt, MissionEngine.SLOW_HANDS, "handoverSlow", at + "에서 마쳤다고 알리지 않음", "다 마쳤으면 보관함의 단추나 이 화면에서 알려 주세요");
        if (c.phase == Phase.DECLARED) {
            c.observed = r.observed();
            if (!Boolean.FALSE.equals(c.observed)) confirm(m, key, c, cell);
            else unsettled(m, c, c.declaredAt, MissionEngine.SETTLE, "handoverMismatch", at + "에서 마쳤다고 알렸지만 칸에서 감지한 것과 맞지 않음", "물품이 아직 옮겨지지 않은 것으로 보입니다. 칸을 확인해 주세요");
        }
        if (c.phase != Phase.CONFIRMED) return;
        if (c.closingAt == null) {
            c.closingAt = now;
            c.told = c.escalated = false;
            engine.dirty().add(m);
            link.command(id, LockerLink.Command.CLOSE);
        } else if (r.closed()) {
            finish(m, key, c);
        } else {
            unsettled(m, c, c.closingAt, MissionEngine.CLOSING, "doorNotClosed", at + "이 닫히지 않음", "칸이 덜 닫혔습니다. 걸린 것을 치우고 다시 닫아 주세요");
        }
    }

    private void finish(Mission m, String key, Contact c) {
        link.forget(access(m, key));
        if (!key.equals(Lockers.DEPOSIT)) cell(m, key).release();
        engine.leaveContact(m, null, c);
    }

    private void unsettled(Mission m, Contact c, Instant since, Duration grace, String type, String what, String ask) {
        if (!c.told && !now.isBefore(since.plus(grace))) {
            c.told = true;
            engine.event(type, WARN, m, null, null, what);
            if (!c.staff) engine.tell(m, null, ask);
        }
        if (c.escalated || now.isBefore(since.plus(MissionEngine.UNSETTLED))) return;
        c.escalated = true;
        engine.dirty().add(m);
        engine.event(type, ALERT, m, null, null, what + ". " + MissionEngine.UNSETTLED.toMinutes() + "분이 지나도 풀리지 않음. 현장을 확인한 뒤 임무에서 '보관함 확인함'을 눌러 주세요");
    }

    /** 현장을 확인한 운영자가, 장치가 알려 주지 않아도 끝난 것으로 한다. */
    void settle(Mission m, Instant t) {
        now = t;
        for (String key : Lockers.DESK) {
            Contact c = m.contacts.get(key);
            if (c == null || c.phase.compareTo(Phase.OPEN) < 0 || c.phase == Phase.DONE) continue;
            if (c.phase != Phase.CONFIRMED) {
                c.declaredBy = "조치 결과";
                c.observed = null;
                confirm(m, key, c, cell(m, key));
            }
            finish(m, key, c);
            return;
        }
        throw new IllegalArgumentException("확인할 보관함 인계가 없습니다");
    }

    private void confirm(Mission m, String key, Contact c, Cell cell) {
        Delivery d = m.delivery;
        c.confirmedAt = now;
        engine.phase(m, c, Phase.CONFIRMED);
        engine.event("handoverConfirmed", INFO, m, null, null, m.title + ": " + c.who + " 인계 확정, " + cell.place() + " (" + c.declaredBy + (c.observed == null ? ", 감지 장치 없음)" : ", 감지됨)"));
        if (key.equals(Lockers.DEPOSIT)) {
            cell.full = true;
            d.deadline = d.deadline.plus(Duration.between(cell.at, now)); // 기한은 물품을 받은 때부터 센다
            engine.keepTrying(m);
            c.notice = cell.place() + "에 넣은 것을 확인함. 로봇이 꺼내 " + MissionEngine.hm(d.deadline) + "까지 전달합니다";
            return;
        }
        cell.full = false; // 칸은 닫힌 뒤에 비운다
        if (key.equals(Lockers.HUB_OUT)) {
            m.relay.heldAt = m.relay.hubs.getFirst().name();
            engine.event("parcelAtHub", INFO, m, null, null, m.title + ": 현장요원이 " + cell.place() + "에서 화물을 꺼내 운행편을 기다림");
            return;
        }
        d.finishedAt = now;
        d.result = key.equals(Lockers.COLLECT) ? Result.DELIVERED : key.equals(Lockers.TAKE_BACK) ? Result.RETURNED : Result.RECOVERED;
        switch (d.result) {
            case DELIVERED -> {
                engine.event("parcelDelivered", INFO, m, null, null, m.title + ": 받는 분이 " + cell.place() + "에서 꺼냄");
                c.notice = "전달 완료. 받는 분이 보관함에서 꺼냄";
            }
            case RETURNED -> {
                engine.event("parcelReturned", INFO, m, null, null, m.title + ": 보내는 분이 " + cell.place() + "에서 되찾아 감");
                c.notice = "물품을 되찾아 가셨습니다";
            }
            default -> {
                engine.event("parcelRecovered", WARN, m, null, null, m.title + ": 현장요원이 " + cell.place() + "에서 화물을 회수함");
                c.notice = "현장요원이 보관함에서 화물을 회수함. 어떻게 돌려드릴지 연락드립니다";
            }
        }
    }

    /** 넣을 때와 꺼낼 때의 시간 한도 */
    private void limits(Mission m) {
        Contact in = m.contacts.get(Lockers.DEPOSIT);
        if (in != null && in.phase == Phase.WAITING && !now.isBefore(m.delivery.from.at.plus(DEPOSIT_LIMIT))) {
            engine.cancel(m, "senderNoShow", WARN, m.title + ": 보내는 분이 " + DEPOSIT_LIMIT.toMinutes() + "분 동안 보관함에 넣지 않아 끝냄");
            return;
        }
        for (String key : List.of(Lockers.COLLECT, Lockers.TAKE_BACK)) {
            Contact c = m.contacts.get(key);
            if (c == null || c.phase != Phase.WAITING) continue;
            Cell cell = cell(m, key);
            if (!now.isBefore(cell.keepUntil)) {
                m.delivery.noShow = true;
                recover(m, "보관 기한이 지남");
            } else if (!c.told && !now.isBefore(cell.keepUntil.minus(REMIND))) {
                c.told = true;
                engine.dirty().add(m);
                engine.tell(m, null, cell.place() + "의 물품을 " + MissionEngine.hm(cell.keepUntil) + "까지 꺼내 주세요. 지나면 현장요원이 회수합니다");
            }
        }
    }

    /** 보관함에 든 화물을 현장요원이 꺼내게 한다. 고객의 코드는 더 쓸 수 없다. */
    void recover(Mission m, String why) {
        Cell cell = m.delivery.stored();
        for (String key : Lockers.DESK) {
            if (m.contacts.get(key) == null || m.contacts.get(key).phase == Phase.DONE) continue;
            m.contacts.remove(key);
            link.forget(access(m, key));
        }
        m.contacts.put(Lockers.RECOVER, Contact.of("현장요원", true, "pin"));
        engine.dirty().add(m);
        engine.event("lockerRecovery", ALERT, m, null, null, m.title + ": " + why + ". " + cell.place() + "의 화물을 현장요원이 회수해야 함. 코드는 임무에 있음");
        engine.tell(m, null, why + ". 현장요원이 " + cell.place() + "의 물품을 회수합니다");
    }

    /** 보내는 분이 넣었던 코드로 칸에서 되찾아 가게 한다. */
    void takeBack(Mission m, Instant t, ConfigSnapshot config) {
        Contact c = Contact.of("보내는 분", false, "pin");
        c.code = m.contacts.get(Lockers.DEPOSIT).code;
        m.contacts.put(Lockers.TAKE_BACK, c);
        Cell cell = m.delivery.stored();
        cell.keepUntil = t.plus(keep(m, config));
        engine.tell(m, null, cell.place() + "에 넣은 물품을 " + MissionEngine.hm(cell.keepUntil) + "까지 꺼내 가 주세요. 넣을 때 쓴 비밀번호로 엽니다");
    }

    private static Duration keep(Mission m, ConfigSnapshot config) {
        return Duration.ofHours(Docs.get(config.services().get(m.serviceId), "robotDelivery", "lockerKeepHours") instanceof Number n ? n.intValue() : KEEP_HOURS);
    }

    /** 로봇이 칸에 넣었다. 꺼낼 사람에게 알린다. */
    void stored(Mission m, Instant t, ConfigSnapshot config) {
        Delivery d = m.delivery;
        Cell cell = d.returning ? d.back : d.to;
        cell.full = true;
        cell.keepUntil = t.plus(keep(m, config));
        if (d.returning) {
            takeBack(m, t, config);
            return;
        }
        m.contacts.put(Lockers.COLLECT, Contact.of("받는 분", false, "pin"));
        engine.tell(m, null, cell.place() + "에 물품이 도착함. 비밀번호로 열어 " + MissionEngine.hm(cell.keepUntil) + "까지 꺼내 주세요");
    }

    /** 되돌려 놓을 칸을 보낸 보관함에서 잡는다. 빈 칸이 없으면 null */
    Cell backTo(Mission m, Instant t, ConfigSnapshot config, Lockers.Ledger cells) {
        Delivery d = m.delivery;
        Map<String, Object> locker = d.from == null ? null : config.lockers().get(d.from.locker);
        return locker == null ? null : Lockers.assign(locker, d.size, d.temperature, cells, t);
    }

    /** 임무가 끝나 쓰지 않는 일을 보관함에서 거둔다. */
    void drop(Mission m) {
        for (String key : List.of(Lockers.DEPOSIT, Lockers.COLLECT, Lockers.TAKE_BACK, Lockers.RECOVER, Lockers.HUB_OUT, Lockers.TO_ROBOT, Lockers.FROM_ROBOT)) link.forget(access(m, key));
    }

    // ---------- 로봇과 보관함 ----------

    /** 로봇이 칸에서 꺼내거나 칸에 넣는다. 사람이 없으므로 선언 없이, 두 장치가 감지한 것이 맞으면 인계를 확정한다. */
    void dock(Mission m, Task t, Step step, Contact c, VehicleState.Contact robot, Instant at) {
        now = at;
        String key = step.contact(), id = access(m, key);
        Cell cell = cell(m, key);
        if (!cell.robotLed && (c.phase == Phase.WAITING || link.report(id) == null)) link.expect(new LockerLink.Access(id, cell.locker, cell.no, null));
        VehicleState.Contact box = cell.robotLed ? null : link.report(id);
        String where = m.title + ": " + t.agentId + "와 " + cell.place();
        if (c.phase == Phase.WAITING) {
            c.arrivedAt = now;
            engine.phase(m, c, Phase.OPENING);
            if (!cell.robotLed) link.command(id, LockerLink.Command.OPEN);
            vehicles.command(t.agentId, cell.robotLed ? VehicleLink.Command.TRANSFER : VehicleLink.Command.OPEN);
        }
        if (c.phase == Phase.OPENING && robot.open() && (box == null || box.open())) {
            c.openedAt = now;
            engine.phase(m, c, Phase.OPEN);
        }
        if (c.phase == Phase.OPENING) engine.unsettled(m, t, c, c.arrivedAt, MissionEngine.CLOSING, "doorNotOpened", where + "의 문이 함께 열리지 않음", null);
        if (c.phase == Phase.OPEN) {
            if (Boolean.TRUE.equals(robot.observed()) && (box == null || !Boolean.FALSE.equals(box.observed()))) {
                c.observed = true;
                c.declaredBy = box == null ? "로봇의 인계 결과" : "두 장치의 감지";
                engine.confirm(m, t, step, c);
                if (box == null) c.closingAt = now; // 닫는 것도 로봇이 한다
            } else {
                engine.unsettled(m, t, c, c.openedAt, MissionEngine.SLOW_HANDS, "handoverMismatch", where + "에서 감지한 것이 맞지 않음", null);
            }
        }
        if (c.phase != Phase.CONFIRMED) return;
        if (c.closingAt == null) {
            c.closingAt = now;
            c.told = c.escalated = false;
            engine.dirty().add(m);
            if (box != null) link.command(id, LockerLink.Command.CLOSE);
            else vehicles.command(t.agentId, VehicleLink.Command.CLOSE);
        } else if (box != null && box.closed() && !c.approved) { // 칸이 닫힌 뒤에 적재함을 닫아야 로봇이 떠난다
            c.approved = true;
            engine.dirty().add(m);
            vehicles.command(t.agentId, VehicleLink.Command.CLOSE);
        } else if (!robot.closed()) {
            engine.unsettled(m, t, c, c.closingAt, MissionEngine.CLOSING, "doorNotClosed", where + "의 문이 닫히지 않음", null);
        }
    }

    /** 로봇이 보관함을 떠났거나, 넣기로 한 칸을 쓰지 않게 되었다. */
    void left(Mission m, String key) {
        link.forget(access(m, key));
        if (key.equals(Lockers.TO_ROBOT)) m.delivery.from.release();
    }
}
