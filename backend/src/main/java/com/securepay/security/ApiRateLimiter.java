package com.securepay.security;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** A bounded process-local fixed window. No credentials, emails or forwarded headers are keys. */
public class ApiRateLimiter {
    private record Window(long start, int count) {}
    private final Map<String, Window> windows = new HashMap<>();
    private final int capacity;
    private final long interval;
    private final LongSupplier clock;
    private long nextCleanup;
    public ApiRateLimiter(int capacity, long interval, LongSupplier clock) {
        if (capacity < 1 || interval < 1) throw new IllegalArgumentException("Invalid limiter configuration");
        this.capacity = capacity; this.interval = interval; this.clock = clock; nextCleanup = clock.getAsLong();
    }
    /** Returns zero on admission, otherwise Retry-After seconds. */
    public synchronized long acquire(String key, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Rate limits must be positive");
        long now = clock.getAsLong();
        if (now >= nextCleanup) {
            windows.values().removeIf(window -> now - window.start() >= interval);
            nextCleanup = now + interval;
        }
        Window old = windows.get(key);
        if (old != null && now - old.start() >= interval) { windows.remove(key); old = null; }
        if (old == null) {
            // Fail closed rather than evict live budgets when the identity table is full.
            if (windows.size() >= capacity) return Math.max(1, (nextCleanup - now + 999) / 1000);
            windows.put(key, new Window(now, 1)); return 0;
        }
        if (old.count() >= limit) return Math.max(1, (interval - (now - old.start()) + 999) / 1000);
        windows.put(key, new Window(old.start(), old.count() + 1)); return 0;
    }
}
