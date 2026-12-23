package io.github.saint4723.mobilityops.account;

/** 다른 묶음의 시험이 설치 코드를 읽고 계정을 다시 읽게 한다 */
public final class AccountTestAccess {
    private AccountTestAccess() {}

    public static String setupCode(Accounts a) {
        return a.setupCode();
    }

    public static void reopen(Accounts a) {
        a.open();
    }
}
