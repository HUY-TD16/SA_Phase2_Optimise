package com.example.cinema.redis;

import com.example.cinema.cache.SeatHoldPort;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Atomic Redis seat hold implementation using key format {@code showtime:{id}:seat:{seatId}}.
 *
 * <p>State machine per seat key:
 * <ul>
 *   <li>Absent: seat is free.</li>
 *   <li>{@code HOLD:<userId>} (TTL 300s): explicit checkout hold owned by userId.</li>
 *   <li>{@code LOCK:<userId>:<token>} (TTL 15s): in-flight booking transaction lock.</li>
 *   <li>{@code __BOOKED__} (TTL 60s): recently committed booking fast-fail guard (deleted on cancel).</li>
 * </ul>
 */
public class RedisSeatHoldService implements SeatHoldPort {

    static final String HOLD_PREFIX = "HOLD:";
    static final String LOCK_PREFIX = "LOCK:";
    static final String BOOKED_VALUE = "__BOOKED__";

    /**
     * Atomically holds all requested seats (SETNX semantics for free seats, idempotent TTL refresh
     * for seats already held by the same user). Fails without partial writes if any seat is held,
     * locked, or marked booked by someone else.
     *
     * <p>Returns: "OK" on success, or the conflicted key string on conflict.
     */
    private static final DefaultRedisScript<String> HOLD_SEATS_SCRIPT = new DefaultRedisScript<>(
            """
            local holdVal = ARGV[1]
            local ttlMs = tonumber(ARGV[2])
            for i = 1, #KEYS do
                local current = redis.call('get', KEYS[i])
                if current and current ~= holdVal then
                    return KEYS[i]
                end
            end
            for i = 1, #KEYS do
                redis.call('set', KEYS[i], holdVal, 'PX', ttlMs)
            end
            return 'OK'
            """,
            String.class
    );

    /**
     * Owner-checked atomic release of explicit holds.
     */
    private static final DefaultRedisScript<Long> RELEASE_HOLD_SCRIPT = new DefaultRedisScript<>(
            """
            local holdVal = ARGV[1]
            local released = 0
            for i = 1, #KEYS do
                if redis.call('get', KEYS[i]) == holdVal then
                    redis.call('del', KEYS[i])
                    released = released + 1
                end
            end
            return released
            """,
            Long.class
    );

    /**
     * Atomically transitions all requested seats from free or HOLD:<userId> to LOCK:<userId>:<token>.
     * Returns a list:
     *   - {'CONFLICT', <1-based-index>} if any seat is held by another user, locked, or booked.
     *   - {'OK', <mask-char-per-key>} where 'H' = previously held by userId, 'N' = newly locked.
     */
    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> ACQUIRE_BOOKING_LOCK_SCRIPT = new DefaultRedisScript<>(
            """
            local expectedHold = ARGV[1]
            local lockVal = ARGV[2]
            local lockTtlMs = tonumber(ARGV[3])
            local flags = {}
            for i = 1, #KEYS do
                local current = redis.call('get', KEYS[i])
                if not current then
                    flags[i] = 'N'
                elseif current == expectedHold then
                    flags[i] = 'H'
                else
                    return {'CONFLICT', tostring(i)}
                end
            end
            for i = 1, #KEYS do
                redis.call('set', KEYS[i], lockVal, 'PX', lockTtlMs)
            end
            return {'OK', table.concat(flags)}
            """,
            List.class
    );

    /**
     * Compare-and-release booking lock: deletes newly locked keys and optionally restores previously
     * held keys back to HOLD:<userId> with hold TTL, only when key still equals LOCK:<userId>:<token>.
     *
     * ARGV[1] = lockVal
     * ARGV[2] = holdVal
     * ARGV[3] = holdTtlMs
     * ARGV[4] = newlyLockedCount (first N KEYS are newly locked; remaining KEYS were previously held)
     * ARGV[5] = restorePrevious ('1' or '0')
     */
    private static final DefaultRedisScript<Long> RELEASE_BOOKING_LOCK_SCRIPT = new DefaultRedisScript<>(
            """
            local lockVal = ARGV[1]
            local holdVal = ARGV[2]
            local holdTtlMs = tonumber(ARGV[3])
            local newlyCount = tonumber(ARGV[4])
            local restore = ARGV[5] == '1'
            local affected = 0
            for i = 1, #KEYS do
                if redis.call('get', KEYS[i]) == lockVal then
                    if i <= newlyCount or not restore then
                        redis.call('del', KEYS[i])
                    else
                        redis.call('set', KEYS[i], holdVal, 'PX', holdTtlMs)
                    end
                    affected = affected + 1
                end
            end
            return affected
            """,
            Long.class
    );

    /**
     * Marks committed seats as booked guard keys with short TTL so concurrent contention waves
     * arriving right after commit fail fast in Redis without hitting PostgreSQL.
     */
    private static final DefaultRedisScript<Long> MARK_BOOKED_SCRIPT = new DefaultRedisScript<>(
            """
            local bookedVal = ARGV[1]
            local ttlMs = tonumber(ARGV[2])
            for i = 1, #KEYS do
                redis.call('set', KEYS[i], bookedVal, 'PX', ttlMs)
            end
            return #KEYS
            """,
            Long.class
    );

    /**
     * Reads current hold value and remaining TTL (ms) for all requested seat keys in one round-trip.
     * Returns flat list: [val1, pttl1, val2, pttl2, ...].
     */
    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> INSPECT_HOLDS_SCRIPT = new DefaultRedisScript<>(
            """
            local result = {}
            for i = 1, #KEYS do
                local val = redis.call('get', KEYS[i])
                if val then
                    local pttl = redis.call('pttl', KEYS[i])
                    result[#result + 1] = tostring(i)
                    result[#result + 1] = val
                    result[#result + 1] = tostring(pttl)
                end
            end
            return result
            """,
            List.class
    );

    private final StringRedisTemplate redisTemplate;
    private final SeatHoldProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final Clock clock;

    public RedisSeatHoldService(
            StringRedisTemplate redisTemplate,
            SeatHoldProperties properties,
            RedisCircuitBreaker circuitBreaker
    ) {
        this(redisTemplate, properties, circuitBreaker, Clock.systemUTC());
    }

    public RedisSeatHoldService(
            StringRedisTemplate redisTemplate,
            SeatHoldProperties properties,
            RedisCircuitBreaker circuitBreaker,
            Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.clock = clock;
    }

    @Override
    public HoldResult holdSeats(UUID showtimeId, List<UUID> seatIds, UUID userId) {
        if (!properties.isEnabled() || !circuitBreaker.isAvailable()) {
            return HoldResult.unavailable();
        }
        if (showtimeId == null || userId == null || seatIds == null || seatIds.isEmpty()) {
            throw new IllegalArgumentException("showtimeId, userId, and non-empty seatIds are required");
        }
        List<UUID> sorted = seatIds.stream().distinct().sorted().toList();
        List<String> keys = toKeys(showtimeId, sorted);
        long ttlMs = Math.max(1000L, properties.getTtl().toMillis());
        long ttlSeconds = Math.max(1L, ttlMs / 1000L);
        String holdValue = holdValue(userId);
        try {
            String reply = redisTemplate.execute(HOLD_SEATS_SCRIPT, keys, holdValue, Long.toString(ttlMs));
            circuitBreaker.recordSuccess();
            if ("OK".equals(reply)) {
                Instant expiresAt = clock.instant().plusMillis(ttlMs);
                return HoldResult.acquired(sorted, ttlSeconds, expiresAt);
            }
            UUID conflictedSeat = extractSeatIdFromKey(reply, sorted);
            return HoldResult.conflict(conflictedSeat);
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SETNX seat_hold", ex);
            return HoldResult.unavailable();
        }
    }

    @Override
    public int releaseSeats(UUID showtimeId, Collection<UUID> seatIds, UUID userId) {
        if (!properties.isEnabled()
                || showtimeId == null
                || userId == null
                || seatIds == null
                || seatIds.isEmpty()
                || !circuitBreaker.isAvailable()) {
            return 0;
        }
        List<UUID> unique = seatIds.stream().distinct().sorted().toList();
        List<String> keys = toKeys(showtimeId, unique);
        try {
            Long released = redisTemplate.execute(RELEASE_HOLD_SCRIPT, keys, holdValue(userId));
            circuitBreaker.recordSuccess();
            return released != null ? released.intValue() : 0;
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("DEL seat_hold", ex);
            return 0;
        }
    }

    @Override
    public List<SeatHoldState> getHolds(UUID showtimeId, Collection<UUID> seatIds) {
        if (!properties.isEnabled()
                || showtimeId == null
                || seatIds == null
                || seatIds.isEmpty()
                || !circuitBreaker.isAvailable()) {
            return List.of();
        }
        List<UUID> ordered = new ArrayList<>(seatIds);
        List<String> keys = toKeys(showtimeId, ordered);
        try {
            @SuppressWarnings("unchecked")
            List<Object> raw = (List<Object>) redisTemplate.execute(INSPECT_HOLDS_SCRIPT, keys);
            circuitBreaker.recordSuccess();
            if (raw == null || raw.isEmpty()) {
                return List.of();
            }
            List<SeatHoldState> states = new ArrayList<>(raw.size() / 3);
            for (int i = 0; i + 2 < raw.size(); i += 3) {
                int oneBasedIdx = Integer.parseInt(raw.get(i).toString());
                String val = raw.get(i + 1).toString();
                long pttlMs = Long.parseLong(raw.get(i + 2).toString());
                long ttlSec = pttlMs > 0 ? Math.max(1L, (pttlMs + 999L) / 1000L) : 0L;
                UUID seatId = ordered.get(oneBasedIdx - 1);
                if (BOOKED_VALUE.equals(val)) {
                    states.add(new SeatHoldState(seatId, null, true, ttlSec));
                } else if (val.startsWith(HOLD_PREFIX)) {
                    UUID holder = parseUuidOrNull(val.substring(HOLD_PREFIX.length()));
                    states.add(new SeatHoldState(seatId, holder, false, ttlSec));
                } else if (val.startsWith(LOCK_PREFIX)) {
                    String rest = val.substring(LOCK_PREFIX.length());
                    int sep = rest.indexOf(':');
                    UUID holder = sep > 0 ? parseUuidOrNull(rest.substring(0, sep)) : null;
                    states.add(new SeatHoldState(seatId, holder, false, ttlSec));
                }
            }
            return states;
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("INSPECT seat_hold", ex);
            return List.of();
        }
    }

    @Override
    public BookingAcquisition acquireForBooking(UUID showtimeId, List<UUID> seatIds, UUID userId) {
        if (!properties.isEnabled()
                || showtimeId == null
                || userId == null
                || seatIds == null
                || seatIds.isEmpty()
                || !circuitBreaker.isAvailable()) {
            return BookingAcquisition.bypassed();
        }
        List<String> keys = toKeys(showtimeId, seatIds);
        String token = UUID.randomUUID().toString();
        String expectedHold = holdValue(userId);
        String lockVal = lockValue(userId, token);
        long lockTtlMs = Math.max(1000L, properties.getBookingLockTtl().toMillis());
        try {
            @SuppressWarnings("unchecked")
            List<Object> reply = (List<Object>) redisTemplate.execute(
                    ACQUIRE_BOOKING_LOCK_SCRIPT,
                    keys,
                    expectedHold,
                    lockVal,
                    Long.toString(lockTtlMs)
            );
            circuitBreaker.recordSuccess();
            if (reply == null || reply.size() < 2) {
                return BookingAcquisition.bypassed();
            }
            String status = reply.get(0).toString();
            if ("CONFLICT".equals(status)) {
                int idx = Integer.parseInt(reply.get(1).toString()) - 1;
                UUID conflicted = (idx >= 0 && idx < seatIds.size()) ? seatIds.get(idx) : seatIds.get(0);
                return BookingAcquisition.conflict(conflicted);
            }
            String mask = reply.get(1).toString();
            List<UUID> newlyLocked = new ArrayList<>();
            List<UUID> previouslyHeld = new ArrayList<>();
            for (int i = 0; i < seatIds.size(); i++) {
                if (i < mask.length() && mask.charAt(i) == 'H') {
                    previouslyHeld.add(seatIds.get(i));
                } else {
                    newlyLocked.add(seatIds.get(i));
                }
            }
            return BookingAcquisition.acquired(token, userId, newlyLocked, previouslyHeld);
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("ACQUIRE booking_lock", ex);
            return BookingAcquisition.bypassed();
        }
    }

    @Override
    public void releaseBookingLock(UUID showtimeId, BookingAcquisition acquisition, boolean restorePreviousHolds) {
        if (!properties.isEnabled()
                || showtimeId == null
                || acquisition == null
                || !acquisition.isAcquired()
                || !circuitBreaker.isAvailable()) {
            return;
        }
        List<UUID> newly = acquisition.newlyLockedSeatIds();
        List<UUID> prev = acquisition.previouslyHeldSeatIds();
        if (newly.isEmpty() && prev.isEmpty()) {
            return;
        }
        List<String> keys = new ArrayList<>(newly.size() + prev.size());
        for (UUID seatId : newly) {
            keys.add(seatHoldKey(showtimeId, seatId));
        }
        for (UUID seatId : prev) {
            keys.add(seatHoldKey(showtimeId, seatId));
        }
        String lockVal = lockValue(acquisition.userId(), acquisition.lockToken());
        String holdVal = holdValue(acquisition.userId());
        long holdTtlMs = Math.max(1000L, properties.getTtl().toMillis());
        try {
            redisTemplate.execute(
                    RELEASE_BOOKING_LOCK_SCRIPT,
                    keys,
                    lockVal,
                    holdVal,
                    Long.toString(holdTtlMs),
                    Integer.toString(newly.size()),
                    restorePreviousHolds ? "1" : "0"
            );
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("RELEASE booking_lock", ex);
        }
    }

    @Override
    public void markSeatsBooked(UUID showtimeId, Collection<UUID> seatIds) {
        if (!properties.isEnabled()
                || showtimeId == null
                || seatIds == null
                || seatIds.isEmpty()
                || !circuitBreaker.isAvailable()) {
            return;
        }
        List<String> keys = toKeys(showtimeId, seatIds);
        long guardTtlMs = Math.max(1000L, properties.getBookedGuardTtl().toMillis());
        try {
            redisTemplate.execute(MARK_BOOKED_SCRIPT, keys, BOOKED_VALUE, Long.toString(guardTtlMs));
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("MARK booked_guard", ex);
        }
    }

    @Override
    public void releaseBookedGuards(UUID showtimeId, Collection<UUID> seatIds) {
        if (!properties.isEnabled()
                || showtimeId == null
                || seatIds == null
                || seatIds.isEmpty()
                || !circuitBreaker.isAvailable()) {
            return;
        }
        List<String> keys = toKeys(showtimeId, seatIds);
        try {
            redisTemplate.delete(keys);
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("DEL booked_guard", ex);
        }
    }

    public String seatHoldKey(UUID showtimeId, UUID seatId) {
        return properties.getKeyPrefix() + ":" + showtimeId + ":seat:" + seatId;
    }

    private List<String> toKeys(UUID showtimeId, Collection<UUID> seatIds) {
        List<String> keys = new ArrayList<>(seatIds.size());
        for (UUID seatId : seatIds) {
            keys.add(seatHoldKey(showtimeId, seatId));
        }
        return keys;
    }

    private static String holdValue(UUID userId) {
        return HOLD_PREFIX + userId;
    }

    private static String lockValue(UUID userId, String token) {
        return LOCK_PREFIX + userId + ":" + token;
    }

    private static UUID extractSeatIdFromKey(String key, List<UUID> candidates) {
        if (key != null) {
            int idx = key.lastIndexOf(':');
            if (idx >= 0 && idx + 1 < key.length()) {
                UUID parsed = parseUuidOrNull(key.substring(idx + 1));
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private static UUID parseUuidOrNull(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
