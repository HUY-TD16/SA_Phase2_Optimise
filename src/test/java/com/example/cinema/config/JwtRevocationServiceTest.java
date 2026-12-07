package com.example.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.cinema.modules.identity.business.AuthenticatedUser;
import com.example.cinema.modules.identity.business.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;

class JwtRevocationServiceTest {
    private static final String SECRET = "jwt-revocation-test-secret-at-least-32-bytes";
    private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");

    @Test
    void logoutRevokesIssuedJtiUntilExpirationAndFilterRejectsOldToken() throws Exception {
        JwtTokenService tokens = new JwtTokenService(SECRET, 3600, Clock.fixed(NOW, ZoneOffset.UTC));
        Map<String, Long> revoked = new HashMap<>();
        JwtRevocationStore store = new JwtRevocationStore() {
            @Override
            public void revoke(String tokenId, long ttlSeconds) {
                revoked.put(tokenId, ttlSeconds);
            }

            @Override
            public boolean isRevoked(String tokenId) {
                return revoked.containsKey(tokenId);
            }
        };
        JwtRevocationService service = new JwtRevocationService(tokens, store);
        AuthenticationEntryPoint unauthorized = (request, response, exception) -> response.setStatus(401);
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(
                tokens, unauthorized, request -> false, service, new ObjectMapper());
        String raw = tokens.issue(new AuthenticatedUser(UUID.randomUUID(), User.Role.CUSTOMER));
        String jti = tokens.verifyDetails(raw).tokenId();
        assertThat(UUID.fromString(jti).toString()).isEqualTo(jti);

        try {
            assertThat(check(filter, raw).getStatus()).isEqualTo(200);
            service.revoke(raw);
            assertThat(revoked).containsEntry(jti, 3600L);
            assertThat(check(filter, raw).getStatus()).isEqualTo(401);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void redisStoreUsesExpiringKeyAndChecksSameJti() {
        @SuppressWarnings("unchecked")
        StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> commands = mock(RedisCommands.class);
        when(connection.sync()).thenReturn(commands);
        when(commands.exists(anyString())).thenReturn(1L);
        RedisJwtRevocationStore store = new RedisJwtRevocationStore(connection);

        store.revoke("token-123", 47);
        assertThat(store.isRevoked("token-123")).isTrue();
        verify(commands).setex("jwt:revoked:token-123", 47, "1");
        verify(commands).exists(eq("jwt:revoked:token-123"));
    }

    @Test
    void revocationTtlUsesOnlyTimeRemainingOnToken() {
        JwtTokenService issuer = new JwtTokenService(SECRET, 3600, Clock.fixed(NOW, ZoneOffset.UTC));
        String raw = issuer.issue(new AuthenticatedUser(UUID.randomUUID(), User.Role.CUSTOMER));
        JwtTokenService verifier = new JwtTokenService(
                SECRET, 3600, Clock.fixed(NOW.plusSeconds(3570), ZoneOffset.UTC));
        JwtRevocationStore store = mock(JwtRevocationStore.class);

        new JwtRevocationService(verifier, store).revoke(raw);

        verify(store).revoke(eq(verifier.verifyDetails(raw).tokenId()), eq(30L));
    }

    private MockHttpServletResponse check(JwtAuthenticationFilter filter, String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/users/me");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
