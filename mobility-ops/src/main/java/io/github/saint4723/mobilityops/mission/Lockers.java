package io.github.saint4723.mobilityops.mission;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mobilityops.assign.Planner;
import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.link.Step;
import io.github.saint4723.mobilityops.mission.Mission.Cell;
import io.github.saint4723.mobilityops.mission.Mission.Contact;
import io.github.saint4723.mobilityops.mission.Mission.Task;

/** 무인보관함의 칸을 고르고, 배송의 싣는 곳이나 받는 곳을 문 앞과 보관함 사이에서 바꾼다. */
public final class Lockers {
    /** 사람이 보관함에서 하는 일의 접점: 보내는 분이 넣기, 받는 분이 꺼내기, 보내는 분이 돌려받기, 현장요원이 회수하기, 현장요원이 노선 운행편에 실으려고 꺼내기 */
    public static final String DEPOSIT = "deposit", COLLECT = "collect", TAKE_BACK = "take-back", RECOVER = "recover", HUB_OUT = "hub-out";
    public static final List<String> DESK = List.of(DEPOSIT, COLLECT, TAKE_BACK, RECOVER, HUB_OUT);
    /** 로봇과 보관함의 접점: 칸에서 꺼내 싣기, 칸에 넣기 */
    public static final String TO_ROBOT = "locker-load", FROM_ROBOT = "locker-drop";
    private static final List<String> SIZES = List.of("S", "M", "L");
    private static final int PICKUP_WAIT_SEC = 600;

    private Lockers() {}

    /**
     * 칸을 정할 때 아는 것.
     *
     * @param used   이미 쓰고 있거나 쓰기로 한 칸 (Cell.key)
     * @param linked 플랫폼과 연결된 보관함인지
     * @param planner 빈 칸 가운데 하나를 고르는 쪽
     */
    public record Ledger(Set<String> used, Predicate<String> linked, Planner planner) {}

    /** 이 배송로봇 서비스가 쓰는 보관함 */
    public static List<Map<String, Object>> of(ConfigSnapshot cfg, String serviceId) {
        return ConfigSnapshot.strings(Docs.get(cfg.services().get(serviceId), "robotDelivery", "lockers")).stream().map(cfg.lockers()::get).filter(l -> l != null).toList();
    }

    /** 이 화물을 넣을 수 있는 빈 칸들. 작은 칸부터 */
    private static List<Cell> free(Map<String, Object> locker, String size, String temperature, Ledger ledger, Instant now) {
        String id = Docs.str(locker, "id");
        if (Boolean.FALSE.equals(locker.get("enabled")) || !ledger.linked().test(id) || !ConfigSnapshot.within(ConfigSnapshot.strings(locker.get("operatingHours")), now)) return List.of();
        List<Cell> out = new ArrayList<>();
        Map<String, Object> stop = Docs.map(locker, locker.containsKey("stopPoint") ? "stopPoint" : "location");
        int no = 0;
        for (Map<String, Object> group : Docs.maps(locker, "compartments")) {
            String kept = group.containsKey("temperature") ? Docs.str(group, "temperature") : "ambient";
            boolean fits = SIZES.indexOf(Docs.str(group, "size")) >= SIZES.indexOf(size) && kept.equals(temperature);
            for (int i = 0; i < ((Number) group.get("count")).intValue(); i++) {
                no++;
                if (!fits || ledger.used().contains(id + "#" + no)) continue;
                Cell c = new Cell();
                c.locker = id;
                c.name = Docs.str(locker, "name");
                c.no = no;
                c.size = Docs.str(group, "size");
                c.x = Docs.num(stop.get("x"));
                c.y = Docs.num(stop.get("y"));
                c.robotLed = !ConfigSnapshot.strings(locker.get("handoverModes")).contains("solutionLed"); // 둘 다 되면 플랫폼이 여닫는다
                c.held = true;
                c.at = now;
                out.add(c);
            }
        }
        out.sort(Comparator.comparingInt(c -> SIZES.indexOf(c.size)));
        return out;
    }

    /** 빈 칸 하나를 잡는다. 없으면 null */
    public static Cell assign(Map<String, Object> locker, String size, String temperature, Ledger ledger, Instant now) {
        List<Cell> cells = free(locker, size, temperature, ledger, now);
        return cells.isEmpty() ? null : Planner.ask(() -> ledger.planner().cell(cells), cells);
    }

    /** 고를 수 있는 보관함과 그곳의 빈 칸 수 */
    public record Offer(String id, String name, double x, double y, int free) {}

    /** 이 화물을 넣을 빈 칸이 있는 보관함을 (x, y)에서 가까운 순서로 추천한다. */
    public static List<Offer> offers(ConfigSnapshot cfg, String serviceId, String size, String temperature, double x, double y, Ledger ledger, Instant now) {
        List<Offer> out = new ArrayList<>();
        for (Map<String, Object> l : of(cfg, serviceId)) {
            List<Cell> cells = free(l, size, temperature, ledger, now);
            if (!cells.isEmpty()) out.add(new Offer(cells.getFirst().locker, cells.getFirst().name, cells.getFirst().x, cells.getFirst().y, cells.size()));
        }
        out.sort(Comparator.comparingDouble(o -> Math.hypot(o.x() - x, o.y() - y)));
        return out;
    }

    /** 고른 보관함의 칸을 잡는다. 쓸 수 없으면 거절한다. */
    public static Cell pick(ConfigSnapshot cfg, String serviceId, String lockerId, String size, String temperature, Ledger ledger, Instant now) {
        Map<String, Object> l = of(cfg, serviceId).stream().filter(x -> lockerId.equals(x.get("id"))).findFirst().orElseThrow(() -> new IllegalArgumentException("이 서비스가 쓰는 보관함을 골라 주세요"));
        if (!ledger.linked().test(lockerId)) throw new IllegalArgumentException("지금은 연결되지 않은 보관함입니다: " + l.get("name"));
        Cell c = assign(l, size, temperature, ledger, now);
        if (c == null) throw new IllegalArgumentException(l.get("name") + "에 지금 넣을 수 있는 빈 칸이 없습니다. 다른 보관함이나 문 앞을 골라 주세요");
        return c;
    }

    // ---------- 배송의 단계 바꾸기 ----------

    /** 보내는 분이 칸에 넣고, 로봇이 그 칸에서 꺼내 싣는다. */
    public static void pickUpAt(Mission m, Cell cell) {
        String old = m.contacts.containsKey(TemplateExpander.PICKUP) ? TemplateExpander.PICKUP : TO_ROBOT;
        relocate(m, old, TO_ROBOT, cell.x, cell.y, cell.name, Step.act(Step.Type.LOAD, null, null, null));
        m.contacts.put(DEPOSIT, Contact.of("보내는 분", false, "pin"));
        m.delivery.from = cell;
        m.delivery.pickupX = cell.x;
        m.delivery.pickupY = cell.y;
        m.delivery.pickupName = cell.name;
    }

    /** 보내는 분이 로봇에 바로 싣는다. */
    public static void pickUpAtDoor(Mission m, double x, double y) {
        relocate(m, TO_ROBOT, TemplateExpander.PICKUP, x, y, "픽업지", Step.act(Step.Type.LOAD, PICKUP_WAIT_SEC, null, null));
        m.contacts.put(TemplateExpander.PICKUP, Contact.of("보내는 분", false, "pin"));
        m.contacts.remove(DEPOSIT);
        m.delivery.from = null;
        m.delivery.pickupX = x;
        m.delivery.pickupY = y;
        m.delivery.pickupName = "픽업지";
    }

    /** 로봇이 칸에 넣고, 받는 분이 나중에 꺼낸다. */
    public static void deliverTo(Mission m, Cell cell) {
        String old = m.contacts.containsKey(TemplateExpander.DESTINATION) ? TemplateExpander.DESTINATION : FROM_ROBOT;
        relocate(m, old, FROM_ROBOT, cell.x, cell.y, cell.name, Step.act(Step.Type.DROP, null, null, null));
        m.delivery.to = cell;
        m.delivery.destX = cell.x;
        m.delivery.destY = cell.y;
    }

    /** 로봇이 받는 분을 만나 바로 건넨다. */
    public static void deliverToDoor(Mission m, double x, double y, int waitMin) {
        relocate(m, FROM_ROBOT, TemplateExpander.DESTINATION, x, y, "수령지", Step.act(Step.Type.HANDOVER, waitMin * 60, null, null));
        m.contacts.put(TemplateExpander.DESTINATION, Contact.of("받는 분", false, m.delivery.handoverMethod));
        m.delivery.to = null;
        m.delivery.destX = x;
        m.delivery.destY = y;
    }

    /** 접점 key의 단계와 그곳으로 가는 이동을 새 접점으로 바꾼다. */
    private static void relocate(Mission m, String key, String next, double x, double y, String name, Step act) {
        Task go = m.goes(key), at = m.taskOf(key);
        int i = go.lastMove(key);
        go.steps = new ArrayList<>(go.steps);
        go.steps.set(i, Step.move(x, y, name, null, go.steps.get(i).maxSpeedKph(), null));
        at.steps = new ArrayList<>(at.steps.stream().map(s -> key.equals(s.contact()) ? act.contact(next) : s).toList());
        m.contacts.remove(key);
        if (next.equals(TO_ROBOT) || next.equals(FROM_ROBOT)) m.contacts.put(next, Contact.device());
        if (go != at) go.title = next.equals(TemplateExpander.PICKUP) ? "픽업지로 이동" : next.equals(TemplateExpander.DESTINATION) ? "수령지로 이동" : "무인보관함으로 이동";
        at.title = switch (next) {
            case TO_ROBOT -> "무인보관함에서 화물 꺼내 싣기";
            case FROM_ROBOT -> "무인보관함에 화물 넣기";
            case TemplateExpander.PICKUP -> "화물 적재";
            default -> "수령인 인증 후 전달";
        };
    }
}
