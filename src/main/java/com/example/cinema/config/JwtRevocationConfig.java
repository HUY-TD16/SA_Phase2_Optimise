package com.example.cinema.config;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "cinema.jwt.revocation.enabled", havingValue = "true")
class JwtRevocationConfig {
    @Bean(destroyMethod = "shutdown")
    RedisClient jwtRevocationRedisClient(
            @Value("${cinema.auth.rate-limit.redis-host}") String host,
            @Value("${cinema.auth.rate-limit.redis-port}") int port) {
        RedisClient client = RedisClient.create("redis://" + host + ":" + port);
        client.setDefaultTimeout(Duration.ofMillis(500));
        return client;
    }

    @Bean(destroyMethod = "close")
    StatefulRedisConnection<String, String> jwtRevocationConnection(
            @Qualifier("jwtRevocationRedisClient") RedisClient jwtRevocationRedisClient) {
        return jwtRevocationRedisClient.connect();
    }

    @Bean
    JwtRevocationStore jwtRevocationStore(StatefulRedisConnection<String, String> jwtRevocationConnection) {
        return new RedisJwtRevocationStore(jwtRevocationConnection);
    }

    @Bean
    JwtRevocationService jwtRevocationService(JwtTokenService tokenService, JwtRevocationStore store) {
        return new JwtRevocationService(tokenService, store);
    }
}
