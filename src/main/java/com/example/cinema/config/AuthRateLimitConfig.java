package com.example.cinema.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "cinema.auth.rate-limit.enabled", havingValue = "true")
class AuthRateLimitConfig {
    @Bean(destroyMethod = "shutdown")
    RedisClient authRateLimitRedisClient(
            @Value("${cinema.auth.rate-limit.redis-host}") String host,
            @Value("${cinema.auth.rate-limit.redis-port}") int port) {
        RedisClient client = RedisClient.create("redis://" + host + ":" + port);
        client.setDefaultTimeout(Duration.ofMillis(500));
        return client;
    }

    @Bean(destroyMethod = "close")
    StatefulRedisConnection<byte[], byte[]> authRateLimitConnection(
            @Qualifier("authRateLimitRedisClient") RedisClient authRateLimitRedisClient) {
        return authRateLimitRedisClient.connect(ByteArrayCodec.INSTANCE);
    }

    @Bean
    LettuceBasedProxyManager<byte[]> authRateLimitManager(StatefulRedisConnection<byte[], byte[]> authRateLimitConnection) {
        return Bucket4jLettuce.casBasedBuilder(authRateLimitConnection)
                .expirationAfterWrite(io.github.bucket4j.distributed.ExpirationAfterWriteStrategy
                        .basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(2)))
                .build();
    }

    @Bean
    AuthRateLimitingFilter authRateLimitingFilter(
            LettuceBasedProxyManager<byte[]> authRateLimitManager,
            ObjectMapper objectMapper,
            @Value("${cinema.auth.rate-limit.capacity}") long capacity,
            @Value("${cinema.auth.rate-limit.period-seconds}") long periodSeconds) {
        if (capacity < 1 || periodSeconds < 1) {
            throw new IllegalArgumentException("Auth rate limit capacity and period must be positive");
        }
        BucketConfiguration configuration = BucketConfiguration.builder()
                .addLimit(Bandwidth.builder().capacity(capacity)
                        .refillIntervally(capacity, Duration.ofSeconds(periodSeconds)).build())
                .build();
        return new AuthRateLimitingFilter(authRateLimitManager, configuration, objectMapper);
    }

    @Bean
    FilterRegistrationBean<AuthRateLimitingFilter> authRateLimitServletRegistration(AuthRateLimitingFilter filter) {
        FilterRegistrationBean<AuthRateLimitingFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false); // The security chain owns ordering and registration.
        return registration;
    }
}
