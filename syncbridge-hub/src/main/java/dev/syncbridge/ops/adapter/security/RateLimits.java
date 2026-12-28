package dev.syncbridge.ops.adapter.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;

/**
 * In-process token buckets of the ops-api rate limits (docs/11 §2.7): {@code limit} tokens per bucket, refilled
 * continuously at {@code limit} per minute. Per instance (Topology B accepts per-instance limits).
 */
public final class RateLimits {

    private final Clock clock;
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder().expireAfterAccess(Duration.ofMinutes(10))
            .maximumSize(10_000).build();

    public RateLimits(Clock clock) {
        this.clock = clock;
    }

    /** Takes one token from the bucket of {@code key}; returns 0, or the milliseconds until one is available. */
    long take(String key, int limit) {
        long now = clock.millis();
        return buckets.get(key, k -> new Bucket(limit, now)).take(limit, now);
    }

    /** Forgets every bucket (tests start from full buckets). */
    public void reset() {
        buckets.invalidateAll();
    }

    private static final class Bucket {
        private final ReentrantLock lock = new ReentrantLock();
        private double tokens;
        private long lastMillis;

        Bucket(int limit, long nowMillis) {
            this.tokens = limit;
            this.lastMillis = nowMillis;
        }

        long take(int limit, long nowMillis) {
            lock.lock();
            try {
                double perMilli = limit / 60_000.0;
                tokens = Math.min(limit, tokens + Math.max(0, nowMillis - lastMillis) * perMilli);
                lastMillis = Math.max(lastMillis, nowMillis);
                if (tokens >= 1) {
                    tokens -= 1;
                    return 0;
                }
                return (long) Math.ceil((1 - tokens) / perMilli);
            } finally {
                lock.unlock();
            }
        }
    }
}
