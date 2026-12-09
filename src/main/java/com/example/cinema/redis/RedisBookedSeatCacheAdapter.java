package com.example.cinema.redis;

import com.example.cinema.cache.BookedSeatCachePort;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Redis Set cache for booked seat IDs per showtime (`{prefix}:seats:booked:{showtimeId}`)
 * paired with a monotonic version key (`{prefix}:seats:ver:{showtimeId}`) and a version-validated
 * local Caffeine snapshot. Uses a sentinel member ("__EMPTY__") to distinguish an empty cached
 * showtime from a cache miss, atomic Lua scripts, TTL jitter, anti-stampede locking,
 * and automatic fallback to PostgreSQL when Redis is unavailable.
 */
public class RedisBookedSeatCacheAdapter implements BookedSeatCachePort {

    static final String EMPTY_SENTINEL = "__EMPTY__";

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> READ_SET_AND_VERSION_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('exists', KEYS[1]) == 0 then
                return {}
            end
            local ver
            if redis.call('exists', KEYS[2]) == 0 then
                redis.call('set', KEYS[2], ARGV[1])
                ver = tonumber(ARGV[1])
                local pttl = redis.call('pttl', KEYS[1])
                if pttl > 0 then
                    redis.call('pexpire', KEYS[2], pttl)
                end
            else
                ver = redis.call('get', KEYS[2])
            end
            local members = redis.call('smembers', KEYS[1])
            local out = { string.format('%.0f', tonumber(ver)) }
            for i = 1, #members do
                out[#out + 1] = members[i]
            end
            return out
            """,
            List.class
    );

    private static final DefaultRedisScript<Long> REPLACE_SET_WITH_TTL_SCRIPT = new DefaultRedisScript<>(
            """
            redis.call('del', KEYS[1])
            for i = 3, #ARGV do
                redis.call('sadd', KEYS[1], ARGV[i])
            end
            local ttl = tonumber(ARGV[1])
            redis.call('pexpire', KEYS[1], ttl)
            local ver
            if redis.call('exists', KEYS[2]) == 0 then
                redis.call('set', KEYS[2], ARGV[2])
                ver = tonumber(ARGV[2])
            else
                ver = redis.call('incr', KEYS[2])
            end
            redis.call('pexpire', KEYS[2], ttl)
            return ver
            """,
            Long.class
    );

    private static final DefaultRedisScript<Long> SADD_IF_EXISTS_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('exists', KEYS[1]) == 1 then
                for i = 2, #ARGV do
                    redis.call('sadd', KEYS[1], ARGV[i])
                end
                local ver
                if redis.call('exists', KEYS[2]) == 0 then
                    redis.call('set', KEYS[2], ARGV[1])
                    ver = tonumber(ARGV[1])
                else
                    ver = redis.call('incr', KEYS[2])
                end
                local pttl = redis.call('pttl', KEYS[1])
                if pttl > 0 then
                    redis.call('pexpire', KEYS[2], pttl)
                end
                return ver
            end
            return 0
            """,
            Long.class
    );

    private static final DefaultRedisScript<Long> SREM_IF_EXISTS_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('exists', KEYS[1]) == 1 then
                for i = 2, #ARGV do
                    redis.call('srem', KEYS[1], ARGV[i])
                end
                local ver
                if redis.call('exists', KEYS[2]) == 0 then
                    redis.call('set', KEYS[2], ARGV[1])
                    ver = tonumber(ARGV[1])
                else
                    ver = redis.call('incr', KEYS[2])
                end
                local pttl = redis.call('pttl', KEYS[1])
                if pttl > 0 then
                    redis.call('pexpire', KEYS[2], pttl)
                end
                return ver
            end
            return 0
            """,
            Long.class
    );

    private static final int LOCK_STRIPES = 64;

    private final StringRedisTemplate redisTemplate;
    private final L2CacheProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final ReentrantLock[] showtimeLocks = createLocks(LOCK_STRIPES);
    private final Cache<UUID, LocalBookedSnapshot> localSnapshots;
    private final AtomicLong versionSeed = new AtomicLong(Math.max(1L, System.currentTimeMillis()));

    public RedisBookedSeatCacheAdapter(
            StringRedisTemplate redisTemplate,
            L2CacheProperties properties,
            RedisCircuitBreaker circuitBreaker
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        Duration snapshotTtl = properties.getBookedSeatsTtl();
        if (snapshotTtl == null || snapshotTtl.isZero() || snapshotTtl.isNegative()) {
            snapshotTtl = Duration.ofSeconds(60);
        }
        this.localSnapshots = Caffeine.newBuilder()
                .maximumSize(500)
                .expireAfterWrite(snapshotTtl)
                .build();
    }

    @Override
    public Set<UUID> getOrLoad(UUID showtimeId, Supplier<Set<UUID>> dbLoader) {
        return getOrLoadVersioned(showtimeId, dbLoader).bookedSeatIds();
    }

    @Override
    public long currentVersion(UUID showtimeId) {
        if (showtimeId == null || !circuitBreaker.isAvailable()) {
            return -1L;
        }
        try {
            String raw = redisTemplate.opsForValue().get(versionKey(showtimeId));
            circuitBreaker.recordSuccess();
            if (raw == null || raw.isBlank()) {
                return -1L;
            }
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0L ? parsed : -1L;
        } catch (NumberFormatException ex) {
            return -1L;
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("GET booked_seats_ver", ex);
            return -1L;
        }
    }

    @Override
    public VersionedBookedSeats getOrLoadVersioned(UUID showtimeId, Supplier<Set<UUID>> dbLoader) {
        if (showtimeId == null) {
            return new VersionedBookedSeats(dbLoader.get(), -1L);
        }

        LocalBookedSnapshot local = localSnapshots.getIfPresent(showtimeId);
        if (local != null) {
            long remoteVersion = currentVersion(showtimeId);
            if (remoteVersion > 0L && local.version() == remoteVersion) {
                return new VersionedBookedSeats(local.bookedSeatIds(), local.version());
            }
        }

        LocalBookedSnapshot cached = readFromRedis(showtimeId);
        if (cached != null) {
            cacheLocalSnapshot(showtimeId, cached);
            return new VersionedBookedSeats(cached.bookedSeatIds(), cached.version());
        }
        if (!circuitBreaker.isAvailable()) {
            return new VersionedBookedSeats(dbLoader.get(), -1L);
        }

        ReentrantLock lock = lockFor(showtimeId);
        lock.lock();
        try {
            LocalBookedSnapshot lockLocal = localSnapshots.getIfPresent(showtimeId);
            if (lockLocal != null) {
                long recheckVer = currentVersion(showtimeId);
                if (recheckVer > 0L && lockLocal.version() == recheckVer) {
                    return new VersionedBookedSeats(lockLocal.bookedSeatIds(), lockLocal.version());
                }
            }
            LocalBookedSnapshot rechecked = readFromRedis(showtimeId);
            if (rechecked != null) {
                cacheLocalSnapshot(showtimeId, rechecked);
                return new VersionedBookedSeats(rechecked.bookedSeatIds(), rechecked.version());
            }
            Set<UUID> fromDb = Collections.unmodifiableSet(new HashSet<>(dbLoader.get()));
            long writtenVersion = writeToRedis(showtimeId, fromDb);
            if (writtenVersion > 0L) {
                cacheLocalSnapshot(showtimeId, new LocalBookedSnapshot(writtenVersion, fromDb));
            }
            return new VersionedBookedSeats(fromDb, writtenVersion);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void onSeatsBooked(UUID showtimeId, Collection<UUID> seatIds) {
        if (showtimeId == null || seatIds == null || seatIds.isEmpty() || !circuitBreaker.isAvailable()) {
            return;
        }
        try {
            Object[] args = new Object[seatIds.size() + 1];
            args[0] = Long.toString(nextVersionSeed());
            int idx = 1;
            for (UUID seatId : seatIds) {
                args[idx++] = seatId.toString();
            }
            Long newVersion = redisTemplate.execute(
                    SADD_IF_EXISTS_SCRIPT,
                    List.of(bookedSeatsKey(showtimeId), versionKey(showtimeId)),
                    args
            );
            circuitBreaker.recordSuccess();
            applyLocalMutation(showtimeId, newVersion, seatIds, true);
        } catch (RuntimeException ex) {
            localSnapshots.invalidate(showtimeId);
            circuitBreaker.recordFailure("SADD booked_seats", ex);
        }
    }

    @Override
    public void onSeatsReleased(UUID showtimeId, Collection<UUID> seatIds) {
        if (showtimeId == null || seatIds == null || seatIds.isEmpty() || !circuitBreaker.isAvailable()) {
            return;
        }
        try {
            Object[] args = new Object[seatIds.size() + 1];
            args[0] = Long.toString(nextVersionSeed());
            int idx = 1;
            for (UUID seatId : seatIds) {
                args[idx++] = seatId.toString();
            }
            Long newVersion = redisTemplate.execute(
                    SREM_IF_EXISTS_SCRIPT,
                    List.of(bookedSeatsKey(showtimeId), versionKey(showtimeId)),
                    args
            );
            circuitBreaker.recordSuccess();
            applyLocalMutation(showtimeId, newVersion, seatIds, false);
        } catch (RuntimeException ex) {
            localSnapshots.invalidate(showtimeId);
            circuitBreaker.recordFailure("SREM booked_seats", ex);
        }
    }

    @Override
    public void evictShowtime(UUID showtimeId) {
        if (showtimeId == null) {
            return;
        }
        localSnapshots.invalidate(showtimeId);
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        try {
            redisTemplate.delete(List.of(bookedSeatsKey(showtimeId), versionKey(showtimeId)));
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("DEL booked_seats", ex);
        }
    }

    String bookedSeatsKey(UUID showtimeId) {
        return properties.getKeyPrefix() + ":seats:booked:" + showtimeId;
    }

    String versionKey(UUID showtimeId) {
        return properties.getKeyPrefix() + ":seats:ver:" + showtimeId;
    }

    private void applyLocalMutation(UUID showtimeId, Long newVersion, Collection<UUID> seatIds, boolean add) {
        if (newVersion == null || newVersion <= 0L) {
            localSnapshots.invalidate(showtimeId);
            return;
        }
        final long updatedVersion = newVersion;
        localSnapshots.asMap().compute(showtimeId, (ignored, existing) -> {
            if (existing == null) {
                return null;
            }
            if (updatedVersion <= existing.version()) {
                return existing;
            }
            if (existing.version() != updatedVersion - 1L) {
                return null;
            }
            Set<UUID> next = new HashSet<>(existing.bookedSeatIds());
            if (add) {
                next.addAll(seatIds);
            } else {
                next.removeAll(seatIds);
            }
            return new LocalBookedSnapshot(updatedVersion, Collections.unmodifiableSet(next));
        });
    }

    private void cacheLocalSnapshot(UUID showtimeId, LocalBookedSnapshot snapshot) {
        if (snapshot.version() <= 0L) {
            return;
        }
        localSnapshots.asMap().compute(showtimeId, (ignored, existing) -> {
            if (existing != null && existing.version() >= snapshot.version()) {
                return existing;
            }
            return snapshot;
        });
    }

    private long nextVersionSeed() {
        return versionSeed.updateAndGet(prev -> Math.max(System.currentTimeMillis(), prev + 1L));
    }

    private ReentrantLock lockFor(UUID showtimeId) {
        return showtimeLocks[Math.floorMod(showtimeId.hashCode(), showtimeLocks.length)];
    }

    private static ReentrantLock[] createLocks(int count) {
        ReentrantLock[] locks = new ReentrantLock[count];
        for (int i = 0; i < count; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private LocalBookedSnapshot readFromRedis(UUID showtimeId) {
        if (!circuitBreaker.isAvailable()) {
            return null;
        }
        try {
            @SuppressWarnings("unchecked")
            List<Object> rawReply = redisTemplate.execute(
                    READ_SET_AND_VERSION_SCRIPT,
                    List.of(bookedSeatsKey(showtimeId), versionKey(showtimeId)),
                    Long.toString(nextVersionSeed())
            );
            circuitBreaker.recordSuccess();
            if (rawReply == null || rawReply.isEmpty()) {
                return null;
            }
            long version = Long.parseLong(String.valueOf(rawReply.get(0)).trim());
            Set<UUID> result = HashSet.newHashSet(Math.max(0, rawReply.size() - 2));
            for (int i = 1; i < rawReply.size(); i++) {
                String member = String.valueOf(rawReply.get(i));
                if (!EMPTY_SENTINEL.equals(member)) {
                    result.add(UUID.fromString(member));
                }
            }
            return new LocalBookedSnapshot(version, Collections.unmodifiableSet(result));
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SMEMBERS booked_seats", ex);
            return null;
        }
    }

    private long writeToRedis(UUID showtimeId, Set<UUID> bookedSeatIds) {
        if (!circuitBreaker.isAvailable()) {
            return -1L;
        }
        try {
            Duration ttlWithJitter = TwoLevelCache.applyJitter(
                    properties.getBookedSeatsTtl(),
                    properties.getTtlJitterRatio());
            List<String> args = new ArrayList<>(bookedSeatIds.size() + 3);
            args.add(Long.toString(ttlWithJitter.toMillis()));
            args.add(Long.toString(nextVersionSeed()));
            args.add(EMPTY_SENTINEL);
            for (UUID seatId : bookedSeatIds) {
                args.add(seatId.toString());
            }
            Long version = redisTemplate.execute(
                    REPLACE_SET_WITH_TTL_SCRIPT,
                    List.of(bookedSeatsKey(showtimeId), versionKey(showtimeId)),
                    args.toArray()
            );
            circuitBreaker.recordSuccess();
            return version != null && version > 0L ? version : -1L;
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SET booked_seats", ex);
            return -1L;
        }
    }

    private record LocalBookedSnapshot(long version, Set<UUID> bookedSeatIds) {
    }
}
