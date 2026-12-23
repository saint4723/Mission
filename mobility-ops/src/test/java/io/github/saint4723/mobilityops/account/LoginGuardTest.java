package io.github.saint4723.mobilityops.account;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class LoginGuardTest {
    final LoginGuard guard = new LoginGuard();

    @Test
    void restsAfterFiveFailuresFromOnePlace() {
        for (int i = 0; i < LoginGuard.PER_PLACE; i++) {
            assertFalse(guard.resting("kim", "1.1.1.1", 0));
            guard.failed("kim", "1.1.1.1", 0);
        }
        assertTrue(guard.resting("kim", "1.1.1.1", LoginGuard.REST));
        assertFalse(guard.resting("kim", "2.2.2.2", 0)); // 남이 틀렸다고 다른 곳의 본인까지 막지 않는다
        assertFalse(guard.resting("lee", "1.1.1.1", 0));
        assertFalse(guard.resting("kim", "1.1.1.1", LoginGuard.REST + 1));
    }

    @Test
    void restsWhenManyPlacesTryOneAccount() {
        for (int i = 0; i < LoginGuard.PER_ACCOUNT; i++) guard.failed("kim", "10.0.0." + i, 0);
        assertTrue(guard.resting("kim", "9.9.9.9", 1));
    }

    @Test
    void aSuccessForgetsTheFailures() {
        for (int i = 0; i < LoginGuard.PER_PLACE - 1; i++) guard.failed("kim", "1.1.1.1", 0);
        guard.passed("kim", "1.1.1.1");
        guard.failed("kim", "1.1.1.1", 0);
        assertFalse(guard.resting("kim", "1.1.1.1", 0));
    }
}
