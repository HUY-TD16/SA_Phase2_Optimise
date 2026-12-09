package com.example.cinema.redis;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleValueWrapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Composes optional Caffeine L1 cache with distributed Redis L2 JSON cache.
 * Supports versioned keys, O(1) epoch invalidation, TTL jitter, anti-stampede locking,
 * and fail-fast fallback to L1/DB on Redis errors.
 */
public class TwoLevelCache implements Cache {

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private static final int LOCK_STRIPES = 64;

    private final String name;
    private final CaffeineCache l1Cache;
    private final StringRedisTemplate redisTemplate;
    private final RedisCacheCodec codec;
    private final L2CacheProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final Duration baseTtl;
    private final CacheInvalidationBroadcaster invalidationBroadcaster;
    private final ReentrantLock[] localLocks = createLocks(LOCK_STRIPES);

    public TwoLevelCache(
            String name,
            CaffeineCache l1Cache,
            StringRedisTemplate redisTemplate,
            RedisCacheCodec codec,
            L2CacheProperties properties,
            RedisCircuitBreaker circuitBreaker
    ) {
        this(name, l1Cache, redisTemplate, codec, properties, circuitBreaker, CacheInvalidationBroadcaster.NO_OP);
    }

    public TwoLevelCache(
            String name,
            CaffeineCache l1Cache,
            StringRedisTemplate redisTemplate,
            RedisCacheCodec codec,
            L2CacheProperties properties,
            RedisCircuitBreaker circuitBreaker,
            CacheInvalidationBroadcaster invalidationBroadcaster
    ) {
        this.name = name;
        this.l1Cache = l1Cache;
        this.redisTemplate = redisTemplate;
        this.codec = codec;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.baseTtl = properties.ttlFor(name);
        this.invalidationBroadcaster = invalidationBroadcaster != null
                ? invalidationBroadcaster
                : CacheInvalidationBroadcaster.NO_OP;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Object getNativeCache() {
        return l1Cache != null ? l1Cache.getNativeCache() : redisTemplate;
    }

    public CaffeineCache getL1Cache() {
        return l1Cache;
    }

    @Override
    public ValueWrapper get(Object key) {
        if (l1Cache != null) {
            ValueWrapper l1Value = l1Cache.get(key);
            if (l1Value != null) {
                return l1Value;
            }
        }
        ValueWrapper l2Value = readFromRedis(key);
        if (l2Value != null && l1Cache != null) {
            l1Cache.put(key, l2Value.get());
        }
        return l2Value;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Class<T> type) {
        ValueWrapper wrapper = get(key);
        if (wrapper == null) {
            return null;
        }
        Object value = wrapper.get();
        if (value == null) {
            return null;
        }
        if (type != null && !type.isInstance(value)) {
            throw new IllegalStateException("Cached value is not of required type [" + type.getName() + "]: " + value);
        }
        return (T) value;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Callable<T> valueLoader) {
        if (l1Cache != null) {
            ValueWrapper l1Value = l1Cache.get(key);
            if (l1Value != null) {
                return (T) l1Value.get();
            }
        }

        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            if (l1Cache != null) {
                ValueWrapper l1Value = l1Cache.get(key);
                if (l1Value != null) {
                    return (T) l1Value.get();
                }
            }

            ValueWrapper l2Value = readFromRedis(key);
            if (l2Value != null) {
                if (l1Cache != null) {
                    l1Cache.put(key, l2Value.get());
                }
                return (T) l2Value.get();
            }

            String lockKey = lockKey(key);
            String lockToken = UUID.randomUUID().toString();
            boolean distributedLockAcquired = tryAcquireDistributedLock(lockKey, lockToken);

            if (!distributedLockAcquired && circuitBreaker.isAvailable()) {
                for (int attempt = 0; attempt < properties.getStampedeWaitRetries(); attempt++) {
                    sleepQuietly(properties.getStampedeWaitBackoffMs());
                    ValueWrapper populated = readFromRedis(key);
                    if (populated != null) {
                        if (l1Cache != null) {
                            l1Cache.put(key, populated.get());
                        }
                        return (T) populated.get();
                    }
                }
            }

            try {
                T loaded = invokeLoader(key, valueLoader);
                writeToRedis(key, loaded);
                if (l1Cache != null) {
                    l1Cache.put(key, loaded);
                }
                return loaded;
            } finally {
                if (distributedLockAcquired) {
                    releaseDistributedLock(lockKey, lockToken);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void put(Object key, Object value) {
        if (l1Cache != null) {
            l1Cache.put(key, value);
        }
        writeToRedis(key, value);
    }

    @Override
    public void evict(Object key) {
        if (l1Cache != null) {
            l1Cache.evict(key);
        }
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        try {
            redisTemplate.delete(redisKey(key));
            circuitBreaker.recordSuccess();
            invalidationBroadcaster.publishEvict(name, key);
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("DEL " + name, ex);
        }
    }

    @Override
    public void clear() {
        if (l1Cache != null) {
            l1Cache.clear();
        }
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        try {
            redisTemplate.opsForValue().increment(epochKey());
            circuitBreaker.recordSuccess();
            invalidationBroadcaster.publishClear(name);
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("INCR epoch " + name, ex);
        }
    }

    /**
     * Evicts only this node's in-process L1 entry when notified by a peer node (never re-broadcasts).
     */
    public void evictLocalL1(Object key) {
        if (l1Cache != null && key != null) {
            l1Cache.evict(key);
        }
    }

    /**
     * Clears only this node's in-process L1 cache when notified by a peer node (never re-broadcasts).
     */
    public void clearLocalL1() {
        if (l1Cache != null) {
            l1Cache.clear();
        }
    }

    static Duration applyJitter(Duration baseTtl, double jitterRatio) {
        long baseMillis = Math.max(1L, baseTtl.toMillis());
        if (jitterRatio <= 0.0) {
            return Duration.ofMillis(baseMillis);
        }
        long maxExtra = Math.max(1L, Math.round(baseMillis * jitterRatio));
        long extra = ThreadLocalRandom.current().nextLong(maxExtra + 1);
        return Duration.ofMillis(baseMillis + extra);
    }

    private ValueWrapper readFromRedis(Object key) {
        if (!circuitBreaker.isAvailable()) {
            return null;
        }
        try {
            String raw = redisTemplate.opsForValue().get(redisKey(key));
            circuitBreaker.recordSuccess();
            if (raw == null) {
                return null;
            }
            return new SimpleValueWrapper(codec.deserialize(name, raw));
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("GET " + name, ex);
            return null;
        }
    }

    private void writeToRedis(Object key, Object value) {
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        try {
            String payload = codec.serialize(name, value);
            Duration ttlWithJitter = applyJitter(baseTtl, properties.getTtlJitterRatio());
            redisTemplate.opsForValue().set(redisKey(key), payload, ttlWithJitter);
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("SET " + name, ex);
        }
    }

    private boolean tryAcquireDistributedLock(String lockKey, String token) {
        if (!circuitBreaker.isAvailable()) {
            return false;
        }
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(lockKey, token, properties.getStampedeLockTtl());
            circuitBreaker.recordSuccess();
            return Boolean.TRUE.equals(acquired);
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("LOCK " + name, ex);
            return false;
        }
    }

    private void releaseDistributedLock(String lockKey, String token) {
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, List.of(lockKey), token);
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("UNLOCK " + name, ex);
        }
    }

    private String redisKey(Object key) {
        String epoch = currentEpoch();
        return properties.getKeyPrefix() + ":" + name + ":e" + epoch + ":" + key;
    }

    private String epochKey() {
        return properties.getKeyPrefix() + ":epoch:" + name;
    }

    private String lockKey(Object key) {
        return properties.getKeyPrefix() + ":lock:" + name + ":" + key;
    }

    private String currentEpoch() {
        String value = redisTemplate.opsForValue().get(epochKey());
        return value != null ? value : "0";
    }

    private ReentrantLock lockFor(Object key) {
        int index = key == null ? 0 : Math.floorMod(key.hashCode(), localLocks.length);
        return localLocks[index];
    }

    private static ReentrantLock[] createLocks(int count) {
        ReentrantLock[] locks = new ReentrantLock[count];
        for (int i = 0; i < count; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private static <T> T invokeLoader(Object key, Callable<T> valueLoader) {
        try {
            return valueLoader.call();
        } catch (Exception ex) {
            throw new ValueRetrievalException(key, valueLoader, ex);
        }
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
