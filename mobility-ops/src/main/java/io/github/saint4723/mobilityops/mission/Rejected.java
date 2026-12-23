package io.github.saint4723.mobilityops.mission;

/** 요청을 받지 않는 이유. 차량 이름처럼 운영자에게만 보여 줄 것은 detail에 따로 담는다. */
public class Rejected extends IllegalArgumentException {
    private final String reason;

    public Rejected(String reason, String detail) {
        super(reason + detail);
        this.reason = reason;
    }

    /** 고객에게 보여 줄 이유 */
    public String reason() {
        return reason;
    }

    public static String forCustomer(IllegalArgumentException e) {
        return e instanceof Rejected r ? r.reason() : String.valueOf(e.getMessage());
    }
}
