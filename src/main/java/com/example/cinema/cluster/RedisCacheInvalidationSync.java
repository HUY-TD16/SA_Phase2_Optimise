package com.example.cinema.cluster;

import com.example.cinema.redis.CacheInvalidationBroadcaster;
import com.example.cinema.redis.RedisCircuitBreaker;
import com.example.cinema.redis.TwoLevelCache;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Synchronizes in-process Caffeine L1 caches across all stateless API instances
 * using Redis Pub/Sub invalidation events ({@code nodeId|cacheName|EVICT/CLEAR|typedKey}).
 */
public class RedisCacheInvalidationSync implements CacheInvalidationBroadcaster, MessageListener {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheInvalidationSync.class);

    private final StringRedisTemplate redisTemplate;
    private final ClusterProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final ConcurrentHashMap<String, TwoLevelCache> registeredCaches = new ConcurrentHashMap<>();
    private final Counter publishedCounter;
    private final Counter receivedCounter;

    public RedisCacheInvalidationSync(
            StringRedisTemplate redisTemplate,
            ClusterProperties properties,
            RedisCircuitBreaker circuitBreaker,
            MeterRegistry meterRegistry
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.publishedCounter = meterRegistry != null
                ? Counter.builder("cinema.cluster.cache.invalidations.published")
                        .description("Cross-node L1 cache invalidations published via Redis Pub/Sub")
                        .register(meterRegistry)
                : null;
        this.receivedCounter = meterRegistry != null
                ? Counter.builder("cinema.cluster.cache.invalidations.received")
                        .description("Cross-node L1 cache invalidations applied from peer nodes")
                        .register(meterRegistry)
                : null;
    }

    @Override
    public void registerCache(TwoLevelCache cache) {
        if (cache != null) {
            registeredCaches.put(cache.getName(), cache);
        }
    }

    @Override
    public void publishEvict(String cacheName, Object key) {
        if (!properties.isCacheSyncEnabled() || cacheName == null || key == null || !circuitBreaker.isAvailable()) {
            return;
        }
        String message = formatMessage(properties.getNodeId(), cacheName, key);
        publishRaw(message);
    }

    @Override
    public void publishClear(String cacheName) {
        if (!properties.isCacheSyncEnabled() || cacheName == null || !circuitBreaker.isAvailable()) {
            return;
        }
        publishRaw(properties.getNodeId() + "|" + cacheName + "|CLEAR|");
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || !properties.isCacheSyncEnabled()) {
            return;
        }
        try {
            String raw = new String(message.getBody(), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 4);
            if (parts.length < 3) {
                return;
            }
            String sourceNodeId = parts[0];
            if (sourceNodeId.equals(properties.getNodeId())) {
                return;
            }
            String cacheName = parts[1];
            TwoLevelCache cache = registeredCaches.get(cacheName);
            if (cache == null) {
                return;
            }
            String op = parts[2];
            if ("CLEAR".equals(op)) {
                cache.clearLocalL1();
                recordReceived();
            } else if ("EVICT".equals(op) && parts.length == 4) {
                Object decodedKey = decodeKey(parts[3]);
                if (decodedKey != null) {
                    cache.evictLocalL1(decodedKey);
                } else {
                    cache.clearLocalL1();
                }
                recordReceived();
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to apply cross-node cache invalidation message: {}", ex.getMessage());
        }
    }

    private void publishRaw(String payload) {
        try {
            redisTemplate.convertAndSend(properties.getCacheInvalidationChannel(), payload);
            circuitBreaker.recordSuccess();
            if (publishedCounter != null) {
                publishedCounter.increment();
            }
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("PUBLISH cache-invalidation", ex);
        }
    }

    private void recordReceived() {
        if (receivedCounter != null) {
            receivedCounter.increment();
        }
    }

    static String formatMessage(String nodeId, String cacheName, Object key) {
        if (key instanceof UUID uuid) {
            return nodeId + "|" + cacheName + "|EVICT|U:" + uuid;
        }
        if (key instanceof String str) {
            return nodeId + "|" + cacheName + "|EVICT|S:" + str;
        }
        return nodeId + "|" + cacheName + "|CLEAR|";
    }

    static Object decodeKey(String encoded) {
        if (encoded == null || encoded.length() < 2) {
            return null;
        }
        if (encoded.startsWith("U:")) {
            return UUID.fromString(encoded.substring(2));
        }
        if (encoded.startsWith("S:")) {
            return encoded.substring(2);
        }
        return null;
    }
}
