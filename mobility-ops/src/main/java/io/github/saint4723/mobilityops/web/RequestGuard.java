package io.github.saint4723.mobilityops.web;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 로그인 없이 넣는 요청이 한곳에서 쏟아지지 않게 한다. 한 주소에서 1분에 열 번까지 받는다. */
@Component
class RequestGuard {
    static final int PER_MINUTE = 10;
    private static final long WINDOW = Duration.ofMinutes(1).toNanos();
    private static final int MEMORY = 10_000;

    private final int perMinute;

    private final Map<String, Deque<Long>> seen = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> e) {
            return size() > MEMORY;
        }
    };

    @Autowired
    RequestGuard() {
        this(PER_MINUTE);
    }

    RequestGuard(int perMinute) {
        this.perMinute = perMinute;
    }

    synchronized boolean pass(String address, long now) {
        Deque<Long> times = seen.computeIfAbsent(address, k -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.peekFirst() > WINDOW) times.removeFirst();
        if (times.size() >= perMinute) return false;
        times.addLast(now);
        return true;
    }
}
