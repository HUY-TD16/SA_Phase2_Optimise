package com.example.cinema.config;

public final class JwtRevocationService {
    private final JwtTokenService tokenService;
    private final JwtRevocationStore store;

    JwtRevocationService(JwtTokenService tokenService, JwtRevocationStore store) {
        this.tokenService = tokenService;
        this.store = store;
    }

    public void revoke(String rawToken) {
        JwtTokenService.VerifiedToken token = tokenService.verifyDetails(rawToken);
        store.revoke(token.tokenId(), tokenService.remainingSeconds(token.expiresAt()));
    }

    public boolean isRevoked(String tokenId) {
        return store.isRevoked(tokenId);
    }
}
