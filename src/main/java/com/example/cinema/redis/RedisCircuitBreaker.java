package com.example.cinema.redis;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lightweight fail-fast cooldown guard so Redis outages immediately fall back to L1/PostgreSQL
 * without stalling every request on socket timeouts.
 */
public class RedisCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(RedisCircuitBreaker.class);

    private final long openDurationNanos;
    private final LongSupplier nanoClock;
    private final AtomicLong openUntilNanos = new AtomicLong(0L);

    public RedisCircuitBreaker(Duration openDuration) {
        this(openDuration, System::nanoTime);
    }

    public RedisCircuitBreaker(Duration openDuration, LongSupplier nanoClock) {
        this.openDurationNanos = Math.max(0L, openDuration.toNanos());
        this.nanoClock = nanoClock;
    }

    public boolean isAvailable() {
        long until = openUntilNanos.get();
        if (until == 0L) {
            return true;
        }
        return nanoClock.getAsLong() - until >= 0L;
    }

    public void recordSuccess() {
        if (openUntilNanos.get() != 0L) {
            openUntilNanos.set(0L);
        }
    }

    public void recordFailure(String operation, Throwable error) {
        long now = nanoClock.getAsLong();
        long previous = openUntilNanos.getAndSet(now + openDurationNanos);
        if (previous == 0L || now - previous >= 0L) {
            log.warn("Redis L2 {} failed ({}); falling back to L1/DB for {}ms",
                    operation, error.getClass().getSimpleName() + ": " + error.getMessage(),
                    openDurationNanos / 1_000_000L);
        }
    }

    public void reset() {
        openUntilNanos.set(0L);
    }
}
