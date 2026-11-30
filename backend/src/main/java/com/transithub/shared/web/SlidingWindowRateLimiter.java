package com.transithub.shared.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * At most {@code maxPerWindow} actions per key (for example a network address) in a
 * sliding window, for public endpoints that anyone can call. Kept in memory: a restart
 * resets it, which is acceptable for protecting against floods.
 */
public final class SlidingWindowRateLimiter {

    private static final int MAX_TRACKED_KEYS = 20_000;

    private final Map<String, Deque<Instant>> recent = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int maxPerWindow;
    private final Duration window;

    public SlidingWindowRateLimiter(Clock clock, int maxPerWindow, Duration window) {
        this.clock = clock;
        this.maxPerWindow = maxPerWindow;
        this.window = window;
    }

    /** Records an attempt for the key; false when the key has used up its window. */
    public boolean tryAcquire(String key) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(window);
        if (recent.size() > MAX_TRACKED_KEYS) {
            for (String k : recent.keySet()) {
                recent.computeIfPresent(k, (x, times) -> times.isEmpty() || times.peekLast().isBefore(cutoff) ? null : times);
            }
        }
        boolean[] allowed = {false};
        recent.compute(key, (k, existing) -> {
            Deque<Instant> times = existing == null ? new ArrayDeque<>() : existing;
            while (!times.isEmpty() && times.peekFirst().isBefore(cutoff)) {
                times.pollFirst();
            }
            if (times.size() < maxPerWindow) {
                times.addLast(now);
                allowed[0] = true;
            }
            return times;
        });
        return allowed[0];
    }
}
