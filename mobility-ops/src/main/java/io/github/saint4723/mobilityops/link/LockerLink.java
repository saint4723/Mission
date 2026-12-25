package io.github.saint4723.mobilityops.link;

/** 무인보관함 연동. 시뮬레이터나 실제 보관함 연동이 이 인터페이스를 구현한다. 보관함은 명령 없이 칸을 열지 않는다. */
public interface LockerLink {
    enum Command { OPEN, CLOSE }

    /**
     * 칸 하나를 한 번 쓰는 일.
     *
     * @param id    이 일의 이름. 임무 id/접점 이름
     * @param cell  칸 번호
     * @param proof 사람이 보관함에 넣을 코드의 검증 정보. 로봇이 쓰는 칸이면 null
     */
    record Access(String id, String lockerId, int cell, Order.Proof proof) {}

    /** 이 보관함과 연결되어 있는지 */
    boolean linked(String lockerId);

    /** 칸을 쓸 일을 미리 알린다. 같은 id를 다시 보내면 처음부터 다시 한다. */
    void expect(Access a);

    void command(String accessId, Command c);

    /** 이 칸에서 지금까지 벌어진 일. 모르는 일이면 null */
    VehicleState.Contact report(String accessId);

    /** 끝났거나 그만둔 일을 잊는다. */
    void forget(String accessId);
}
