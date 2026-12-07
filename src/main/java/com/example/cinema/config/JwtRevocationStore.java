package com.example.cinema.config;

public interface JwtRevocationStore {
    void revoke(String tokenId, long ttlSeconds);

    boolean isRevoked(String tokenId);
}
