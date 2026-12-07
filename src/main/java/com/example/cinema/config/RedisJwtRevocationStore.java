package com.example.cinema.config;

import io.lettuce.core.api.StatefulRedisConnection;

final class RedisJwtRevocationStore implements JwtRevocationStore {
    private static final String PREFIX = "jwt:revoked:";
    private final StatefulRedisConnection<String, String> connection;

    RedisJwtRevocationStore(StatefulRedisConnection<String, String> connection) {
        this.connection = connection;
    }

    @Override
    public void revoke(String tokenId, long ttlSeconds) {
        connection.sync().setex(PREFIX + tokenId, ttlSeconds, "1");
    }

    @Override
    public boolean isRevoked(String tokenId) {
        return connection.sync().exists(PREFIX + tokenId) > 0;
    }
}
