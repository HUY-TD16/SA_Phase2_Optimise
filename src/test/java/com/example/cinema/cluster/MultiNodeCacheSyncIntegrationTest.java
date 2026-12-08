package com.example.cinema.cluster;

import com.example.cinema.cache.CacheNames;
import com.example.cinema.modules.movie.business.AgeRating;
import com.example.cinema.modules.movie.business.Movie;
import com.example.cinema.modules.movie.business.MoviePage;
import com.example.cinema.modules.movie.business.MovieStatus;
import com.example.cinema.redis.L2CacheProperties;
import com.example.cinema.redis.RedisCacheCodec;
import com.example.cinema.redis.RedisCircuitBreaker;
import com.example.cinema.redis.TwoLevelCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class MultiNodeCacheSyncIntegrationTest {

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    private LettuceConnectionFactory node1Connection;
    private LettuceConnectionFactory node2Connection;
    private RedisMessageListenerContainer node1Listener;
    private RedisMessageListenerContainer node2Listener;
    private StringRedisTemplate node1Redis;

    private TwoLevelCache node1DetailCache;
    private TwoLevelCache node2DetailCache;
    private TwoLevelCache node1MoviesActiveCache;
    private TwoLevelCache node2MoviesActiveCache;
    private SimpleMeterRegistry node2Metrics;

    @BeforeEach
    void setUp() throws Exception {
        String channel = "cinema:cluster:test:" + UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        RedisCacheCodec codec = new RedisCacheCodec(objectMapper);
        L2CacheProperties l2Properties = new L2CacheProperties();

        node1Connection = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        node1Connection.afterPropertiesSet();
        node2Connection = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        node2Connection.afterPropertiesSet();

        node1Redis = new StringRedisTemplate(node1Connection);
        StringRedisTemplate node2Redis = new StringRedisTemplate(node2Connection);
        node1Redis.getConnectionFactory().getConnection().serverCommands().flushDb();

        ClusterProperties p1 = clusterProps("api-1", channel);
        ClusterProperties p2 = clusterProps("api-2", channel);

        node2Metrics = new SimpleMeterRegistry();
        RedisCacheInvalidationSync sync1 = new RedisCacheInvalidationSync(
                node1Redis, p1, new RedisCircuitBreaker(Duration.ofSeconds(5)), new SimpleMeterRegistry());
        RedisCacheInvalidationSync sync2 = new RedisCacheInvalidationSync(
                node2Redis, p2, new RedisCircuitBreaker(Duration.ofSeconds(5)), node2Metrics);

        node1DetailCache = twoLevelCache(CacheNames.MOVIE_DETAIL, node1Redis, codec, l2Properties, sync1);
        node2DetailCache = twoLevelCache(CacheNames.MOVIE_DETAIL, node2Redis, codec, l2Properties, sync2);
        node1MoviesActiveCache = twoLevelCache(CacheNames.MOVIES_ACTIVE, node1Redis, codec, l2Properties, sync1);
        node2MoviesActiveCache = twoLevelCache(CacheNames.MOVIES_ACTIVE, node2Redis, codec, l2Properties, sync2);

        sync1.registerCache(node1DetailCache);
        sync1.registerCache(node1MoviesActiveCache);
        sync2.registerCache(node2DetailCache);
        sync2.registerCache(node2MoviesActiveCache);

        node1Listener = startListener(node1Connection, sync1, channel);
        node2Listener = startListener(node2Connection, sync2, channel);

        // Ensure Pub/Sub subscriptions on both containers are active before assertions run
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            if (node1Listener.isRunning() && node2Listener.isRunning()) {
                Thread.sleep(100L);
                break;
            }
            Thread.sleep(50L);
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (node1Listener != null) {
            node1Listener.destroy();
        }
        if (node2Listener != null) {
            node2Listener.destroy();
        }
        if (node1Connection != null) {
            node1Connection.destroy();
        }
        if (node2Connection != null) {
            node2Connection.destroy();
        }
    }

    @Test
    void evictingUuidKeyOnNode1InvalidatesPeerNode2LocalL1ViaRedisPubSub() throws Exception {
        UUID movieId = UUID.randomUUID();
        Movie oldMovie = sampleMovie(movieId, "Before Update");
        Movie updatedMovie = sampleMovie(movieId, "After Update");

        // Warm both nodes' local Caffeine L1 + Redis L2
        assertThat(node1DetailCache.get(movieId, () -> oldMovie).getTitle()).isEqualTo("Before Update");
        assertThat(node2DetailCache.get(movieId, () -> oldMovie).getTitle()).isEqualTo("Before Update");
        assertThat(node2DetailCache.getL1Cache().get(movieId)).isNotNull();

        // Admin updates movie on Node 1 -> evicts Redis L2 + broadcasts EVICT|U:<uuid>
        node1DetailCache.evict(movieId);

        // Node 2 must automatically evict its local L1 Caffeine entry via Redis Pub/Sub
        awaitCondition(() -> node2DetailCache.getL1Cache().get(movieId) == null, 3000L);
        assertThat(node2Metrics.counter("cinema.cluster.cache.invalidations.received").count()).isGreaterThanOrEqualTo(1.0);

        // Next read on Node 2 misses L1/L2 and reloads updated DB state
        Movie reloadedOnNode2 = node2DetailCache.get(movieId, () -> updatedMovie);
        assertThat(reloadedOnNode2.getTitle()).isEqualTo("After Update");
    }

    @Test
    void clearingCacheOnNode1ClearsPeerNode2LocalL1AndIgnoresSelfOrigin() throws Exception {
        UUID m1 = UUID.randomUUID();
        MoviePage initialPage = new MoviePage(List.of(sampleMovie(m1, "Page 1")), 1L);
        MoviePage refreshedPage = new MoviePage(List.of(sampleMovie(m1, "Page 1 Updated")), 1L);

        assertThat(node1MoviesActiveCache.get("0:20", () -> initialPage)).isNotNull();
        assertThat(node2MoviesActiveCache.get("0:20", () -> initialPage)).isNotNull();
        assertThat(node2MoviesActiveCache.getL1Cache().get("0:20")).isNotNull();

        double receivedBefore = node2Metrics.counter("cinema.cluster.cache.invalidations.received").count();

        // Node 1 clears MOVIES_ACTIVE -> increments Redis epoch + broadcasts CLEAR
        node1MoviesActiveCache.clear();
        // Node 1 immediately re-populates its own L1 after clear(); self-origin pub/sub must NOT wipe it
        node1MoviesActiveCache.put("0:20", refreshedPage);

        awaitCondition(() -> node2MoviesActiveCache.getL1Cache().get("0:20") == null, 3000L);
        assertThat(node2Metrics.counter("cinema.cluster.cache.invalidations.received").count())
                .isEqualTo(receivedBefore + 1.0);

        // Node 1 kept its freshly populated value despite receiving its own Pub/Sub echo
        assertThat(((MoviePage) node1MoviesActiveCache.getL1Cache().get("0:20").get()).getItems().get(0).getTitle())
                .isEqualTo("Page 1 Updated");
        // Node 2 reads refreshed value from Redis L2
        assertThat(node2MoviesActiveCache.get("0:20", () -> initialPage).getItems().get(0).getTitle())
                .isEqualTo("Page 1 Updated");
        assertThat(node1Redis.opsForValue().get("cinema:cache:v1:epoch:" + CacheNames.MOVIES_ACTIVE))
                .isEqualTo("1");
    }

    private static ClusterProperties clusterProps(String nodeId, String channel) {
        ClusterProperties props = new ClusterProperties();
        props.setNodeId(nodeId);
        props.setCacheSyncEnabled(true);
        props.setCacheInvalidationChannel(channel);
        return props;
    }

    private static TwoLevelCache twoLevelCache(
            String name,
            StringRedisTemplate redisTemplate,
            RedisCacheCodec codec,
            L2CacheProperties l2Properties,
            RedisCacheInvalidationSync sync
    ) {
        CaffeineCache l1 = new CaffeineCache(
                name,
                Caffeine.newBuilder().expireAfterWrite(5, TimeUnit.MINUTES).maximumSize(100).build()
        );
        return new TwoLevelCache(
                name,
                l1,
                redisTemplate,
                codec,
                l2Properties,
                new RedisCircuitBreaker(Duration.ofSeconds(5)),
                sync
        );
    }

    private static RedisMessageListenerContainer startListener(
            LettuceConnectionFactory connectionFactory,
            RedisCacheInvalidationSync sync,
            String channel
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.setMaxSubscriptionRegistrationWaitingTime(1000L);
        container.addMessageListener(sync, new ChannelTopic(channel));
        container.afterPropertiesSet();
        container.start();
        return container;
    }

    private static Movie sampleMovie(UUID id, String title) {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        return new Movie(
                id,
                title,
                "Cluster sync test movie",
                120,
                AgeRating.P,
                LocalDate.of(2026, 12, 1),
                null,
                MovieStatus.NOW_SHOWING,
                now,
                now,
                null
        );
    }

    private static void awaitCondition(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(30L);
        }
        assertThat(condition.getAsBoolean()).as("Condition did not become true within %dms", timeoutMs).isTrue();
    }
}
