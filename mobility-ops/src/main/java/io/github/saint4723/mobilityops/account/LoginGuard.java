package io.github.saint4723.mobilityops.account;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

/** 비밀번호를 마구 넣어 보는 것을 늦춘다. 같은 곳에서 다섯 번, 여러 곳을 합쳐 서른 번 틀리면 1분 동안 받지 않는다. */
@Component
class LoginGuard {
    static final int PER_PLACE = 5, PER_ACCOUNT = 30;
    static final long REST = Duration.ofMinutes(1).toNanos();
    private static final int MEMORY = 10_000;

    private static final class Fails {
        int count;
        long last;
    }

    private final Map<String, Fails> fails = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Fails> e) {
            return size() > MEMORY;
        }
    };

    synchronized boolean resting(String username, String address, long now) {
        return over(username + "\n" + address, PER_PLACE, now) || over(username, PER_ACCOUNT, now);
    }

    private boolean over(String key, int limit, long now) {
        Fails f = fails.get(key);
        if (f == null) return false;
        if (now - f.last > REST) {
            fails.remove(key);
            return false;
        }
        return f.count >= limit;
    }

    synchronized void failed(String username, String address, long now) {
        for (String key : new String[] {username + "\n" + address, username}) {
            Fails f = fails.computeIfAbsent(key, k -> new Fails());
            f.count++;
            f.last = now;
        }
    }

    synchronized void passed(String username, String address) {
        fails.remove(username + "\n" + address);
        fails.remove(username);
    }
}
