package io.github.saint4723.mobilityops.link;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import io.github.saint4723.mobilityops.link.SimulatorLink.Person;

/** 가상 무인보관함. 사람이 와서 코드를 넣고 물품을 옮기는 것까지 흉내 낸다. */
final class SimLockers implements LockerLink {
    /** 보내는 사람이 넣으러 오기까지, 꺼내 갈 사람이 오기까지 걸리는 시간 */
    private static final int DEPOSIT_SEC = 120, COLLECT_SEC = 300;
    /** 거점에 있는 현장요원이 환적할 물품을 꺼내러 오기까지 걸리는 시간 */
    private static final int STAFF_SEC = 60;

    private static final class Desk {
        final Access access;
        double elapsed, openAt = -1, closeAt = -1;

        Desk(Access access) {
            this.access = access;
        }
    }

    private final Map<String, Desk> desks = new HashMap<>();
    private final Function<String, Person> people; // 임무마다 나오는 사람
    private Set<String> placed = Set.of();

    SimLockers(Function<String, Person> people) {
        this.people = people;
    }

    void place(Set<String> lockerIds) {
        placed = Set.copyOf(lockerIds);
    }

    void clear() {
        desks.clear();
    }

    void advance(double sec) {
        desks.values().forEach(d -> d.elapsed += sec);
    }

    @Override
    public boolean linked(String lockerId) {
        return placed.contains(lockerId);
    }

    @Override
    public void expect(Access a) {
        desks.put(a.id(), new Desk(a));
    }

    @Override
    public void command(String accessId, Command c) {
        Desk d = desks.get(accessId);
        if (d == null) return;
        if (c == Command.OPEN && d.openAt < 0) d.openAt = d.elapsed + SimulatorLink.DOOR_SEC;
        if (c == Command.CLOSE && d.closeAt < 0) d.closeAt = d.elapsed + (person(d) == Person.LEAVES_OPEN ? SimulatorLink.AJAR_SEC : SimulatorLink.DOOR_SEC);
    }

    @Override
    public VehicleState.Contact report(String accessId) {
        Desk d = desks.get(accessId);
        if (d == null) return null;
        boolean robot = d.access.proof() == null;
        boolean authenticated = !robot && person(d) != Person.ABSENT && d.elapsed >= (deposit(d) ? DEPOSIT_SEC : key(d).equals("hub-out") ? STAFF_SEC : COLLECT_SEC);
        boolean opened = d.openAt >= 0 && d.elapsed >= d.openAt, closed = d.closeAt >= 0 && d.elapsed >= d.closeAt;
        boolean moved = opened && d.elapsed >= d.openAt + SimulatorLink.HANDS_SEC;
        return new VehicleState.Contact(key(d), authenticated, 0, opened && !closed, moved && !robot ? "보관함 단추" : null,
                moved && (person(d) != Person.FORGETS || d.elapsed >= d.openAt + SimulatorLink.FORGOT_SEC), closed);
    }

    @Override
    public void forget(String accessId) {
        desks.remove(accessId);
    }

    private static String key(Desk d) {
        return d.access.id().substring(d.access.id().indexOf('/') + 1);
    }

    private static boolean deposit(Desk d) {
        return key(d).equals("deposit");
    }

    /** 받는 사람의 행동은 꺼낼 때, 보내는 사람의 행동은 넣을 때 나타난다. 로봇과 직원은 늘 제대로 한다 */
    private Person person(Desk d) {
        Person p = people.apply(d.access.id().split("/")[0]);
        if (deposit(d)) return p == Person.SENDER_ABSENT ? Person.ABSENT : Person.NORMAL;
        return key(d).equals("collect") && p != Person.SENDER_ABSENT ? p : Person.NORMAL;
    }
}
