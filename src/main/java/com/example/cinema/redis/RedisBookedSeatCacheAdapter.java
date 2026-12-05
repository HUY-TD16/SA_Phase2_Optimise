package com.example.cinema.redis;

import com.example.cinema.cache.BookedSeatCachePort;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Redis Set cache for booked seat IDs per showtime (`cinema:seats:booked:v1:{showtimeId}`).
 * Uses a sentinel member ("__EMPTY__") to distinguish an empty cached showtime from a cache miss,
 * Lua scripts for atomic population/updates, TTL jitter, per-showtime anti-stampede locking,
 * and automatic fallback to PostgreSQL when Redis is unavailable.
 */
public class RedisBookedSeatCacheAdapter implements BookedSeatCachePort {

    static final String EMPTY_SENTINEL = "__EMPTY__";

    private static final DefaultRedisScript<Long> REPLACE_SET_WITH_TTL_SCRIPT = new DefaultRedisScript<>(
            """
            redis.call('del', KEYS[1])
            for i = 2, #ARGV do
                redis.call('sadd', KEYS[1], ARGV[i])
            end
            redis.call('pexpire', KEYS[1], tonumber(ARGV[1]))
            return 1
            """,
            Long.class
    );

    private static final DefaultRedisScript<Long> SADD_IF_EXISTS_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('exists', KEYS[1]) == 1 then
                for i = 1, #ARGV do
                    redis.call('sadd', KEYS[1], ARGV[i])
                end
                return 1
            end
            return 0
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final L2CacheProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final ConcurrentHashMap<UUID, Object> showtimeLocks = new ConcurrentHashMap<>();

    public RedisBookedSeatCacheAdapter(
            StringRedisTemplate redisTemplate,
            L2CacheProperties properties,
            RedisCircuitBreaker circuitBreaker
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public Set<UUID> getOrLoad(UUID showtimeId, Supplier<Set<UUID>> dbLoader) {
        if (showtimeId == null) {
            return dbLoader.get();
        }
        Set<UUID> cached = readFromRedis(showtimeId);
        if (cached != null) {
            return cached;
        }
        if (!circuitBreaker.isAvailable()) {
            return dbLoader.get();
        }

        Object lock = showtimeLocks.computeIfAbsent(showtimeId, ignored -> new Object());
        try {
            synchronized (lock) {
                Set<UUID> rechecked = readFromRedis(showtimeId);
                if (rechecked != null) {
                    return rechecked;
                }
                Set<UUID> fromDb = dbLoader.get();
                writeToRedis(showtimeId, fromDb);
                return fromDb;
            }
        } finally {
            showtimeLocks.remove(showtimeId, lock);
        }
    }

    @Override
    public void onSeatsBooked(UUID showtimeId, Collection<UUID> seatIds) {
        if (showtimeId == null || seatIds == null || seatIds.isEmpty() || !circuitBreaker.isAvailable()) {
            return;
        }
        try {
            String[] args = new String[seatIds.size()];
            int idx = 0;
            for (UUID seatId : seatIds) {
                args[idx++] = seatId.toString();
            }
            redisTemplate.execute(SADD_IF_EXISTS_SCRIPT, List.of(bookedSeatsKey(showtimeId)), (Object[]) args);
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SADD booked_seats", ex);
        }
    }

    @Override
    public void onSeatsReleased(UUID showtimeId, Collection<UUID> seatIds) {
        if (showtimeId == null || seatIds == null || seatIds.isEmpty() || !circuitBreaker.isAvailable()) {
            return;
        }
        try {
            Object[] members = seatIds.stream().map(UUID::toString).toArray();
            redisTemplate.opsForSet().remove(bookedSeatsKey(showtimeId), members);
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SREM booked_seats", ex);
        }
    }

    @Override
    public void evictShowtime(UUID showtimeId) {
        if (showtimeId == null || !circuitBreaker.isAvailable()) {
            return;
        }
        try {
            redisTemplate.delete(bookedSeatsKey(showtimeId));
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("DEL booked_seats", ex);
        }
    }

    String bookedSeatsKey(UUID showtimeId) {
        return properties.getKeyPrefix() + ":seats:booked:" + showtimeId;
    }

    private Set<UUID> readFromRedis(UUID showtimeId) {
        if (!circuitBreaker.isAvailable()) {
            return null;
        }
        try {
            Set<String> rawMembers = redisTemplate.opsForSet().members(bookedSeatsKey(showtimeId));
            circuitBreaker.recordSuccess();
            if (rawMembers == null || rawMembers.isEmpty()) {
                return null;
            }
            Set<UUID> result = HashSet.newHashSet(Math.max(0, rawMembers.size() - 1));
            for (String member : rawMembers) {
                if (!EMPTY_SENTINEL.equals(member)) {
                    result.add(UUID.fromString(member));
                }
            }
            return result;
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SMEMBERS booked_seats", ex);
            return null;
        }
    }

    private void writeToRedis(UUID showtimeId, Set<UUID> bookedSeatIds) {
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        try {
            Duration ttlWithJitter = TwoLevelCache.applyJitter(
                    properties.getBookedSeatsTtl(),
                    properties.getTtlJitterRatio());
            List<String> args = new ArrayList<>(bookedSeatIds.size() + 2);
            args.add(Long.toString(ttlWithJitter.toMillis()));
            args.add(EMPTY_SENTINEL);
            for (UUID seatId : bookedSeatIds) {
                args.add(seatId.toString());
            }
            redisTemplate.execute(
                    REPLACE_SET_WITH_TTL_SCRIPT,
                    List.of(bookedSeatsKey(showtimeId)),
                    args.toArray()
            );
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SET booked_seats", ex);
        }
    }
}
