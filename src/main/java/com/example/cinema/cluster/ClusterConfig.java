package com.example.cinema.cluster;

import com.example.cinema.redis.RedisCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
@EnableConfigurationProperties(ClusterProperties.class)
public class ClusterConfig {

    private static final Logger log = LoggerFactory.getLogger(ClusterConfig.class);

    @Bean
    @ConditionalOnProperty(name = "cinema.cluster.expose-node-header", havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<NodeIdentityFilter> nodeIdentityFilterRegistration(ClusterProperties properties) {
        FilterRegistrationBean<NodeIdentityFilter> registration =
                new FilterRegistrationBean<>(new NodeIdentityFilter(properties.getNodeId()));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }

    @Configuration
    @ConditionalOnProperty(name = {"cinema.cache.l2.enabled", "cinema.cluster.cache-sync-enabled"}, havingValue = "true")
    static class RedisCacheSyncConfiguration {

        @Bean
        public RedisCacheInvalidationSync redisCacheInvalidationSync(
                StringRedisTemplate stringRedisTemplate,
                ClusterProperties clusterProperties,
                RedisCircuitBreaker circuitBreaker,
                ObjectProvider<MeterRegistry> meterRegistryProvider
        ) {
            return new RedisCacheInvalidationSync(
                    stringRedisTemplate,
                    clusterProperties,
                    circuitBreaker,
                    meterRegistryProvider.getIfAvailable()
            );
        }

        @Bean(destroyMethod = "destroy")
        public RedisMessageListenerContainer cacheInvalidationListenerContainer(
                RedisConnectionFactory connectionFactory,
                RedisCacheInvalidationSync invalidationSync,
                ClusterProperties clusterProperties
        ) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer() {
                @Override
                public boolean isAutoStartup() {
                    return false;
                }
            };
            container.setConnectionFactory(connectionFactory);
            container.setTaskExecutor(Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "redis-cache-sync");
                t.setDaemon(true);
                return t;
            }));
            container.setRecoveryInterval(5000L);
            container.setMaxSubscriptionRegistrationWaitingTime(200L);
            container.setErrorHandler(t ->
                    log.warn("Cluster L1 cache sync listener error (will recover): {}", t.getMessage()));
            container.addMessageListener(
                    invalidationSync,
                    new ChannelTopic(clusterProperties.getCacheInvalidationChannel())
            );
            return container;
        }

        @Bean
        public SmartLifecycle cacheInvalidationSyncLifecycle(RedisMessageListenerContainer container) {
            return new ResilientCacheSyncLifecycle(container);
        }
    }

    /**
     * Starts Redis Pub/Sub subscription asynchronously so offline/unreachable Redis
     * degrades gracefully instead of aborting application context startup.
     */
    static final class ResilientCacheSyncLifecycle implements SmartLifecycle {

        private final RedisMessageListenerContainer container;
        private final AtomicBoolean running = new AtomicBoolean(false);
        private ScheduledExecutorService starter;

        ResilientCacheSyncLifecycle(RedisMessageListenerContainer container) {
            this.container = container;
        }

        @Override
        public void start() {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            starter = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "redis-cache-sync-starter");
                t.setDaemon(true);
                return t;
            });
            starter.scheduleWithFixedDelay(this::ensureSubscribed, 0L, 5000L, TimeUnit.MILLISECONDS);
        }

        private void ensureSubscribed() {
            if (!running.get() || container.isRunning()) {
                return;
            }
            try {
                container.start();
            } catch (RuntimeException ex) {
                log.warn("Cluster L1 cache sync waiting for Redis (will retry in background): {}", ex.getMessage());
            }
        }

        @Override
        public void stop() {
            if (!running.compareAndSet(true, false)) {
                return;
            }
            if (starter != null) {
                starter.shutdownNow();
                try {
                    starter.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                starter = null;
            }
            try {
                if (container.isRunning()) {
                    container.stop();
                }
            } catch (RuntimeException ignored) {
                // Best-effort shutdown when Redis is already gone.
            }
        }

        @Override
        public boolean isRunning() {
            return running.get();
        }

        @Override
        public int getPhase() {
            return Integer.MAX_VALUE - 5;
        }
    }
}
