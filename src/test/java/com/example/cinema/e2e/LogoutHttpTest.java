package com.example.cinema.e2e;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.cinema.config.JwtTokenService;
import com.example.cinema.modules.identity.business.AuthenticatedUser;
import com.example.cinema.modules.identity.business.User;
import com.example.cinema.modules.identity.business.UserRepository;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.RedisException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState",
        "cinema.movie.enabled=false",
        "cinema.theater.enabled=false",
        "cinema.booking.enabled=false",
        "cinema.jwt.revocation.enabled=true"
})
@ActiveProfiles("test")
class LogoutHttpTest {
    @MockitoBean(name = "userRepositoryAdapter")
    private UserRepository userRepository;

    @MockitoBean(name = "jwtRevocationConnection")
    private StatefulRedisConnection<String, String> connection;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JwtTokenService tokenService;

    @Test
    void logoutImmediatelyRejectsOldBearerTokenWith401() throws Exception {
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> commands = org.mockito.Mockito.mock(RedisCommands.class);
        Set<String> revoked = new HashSet<>();
        when(connection.sync()).thenReturn(commands);
        when(commands.setex(anyString(), eq(3600L), eq("1"))).thenAnswer(invocation -> {
            revoked.add(invocation.getArgument(0));
            return "OK";
        });
        when(commands.exists(anyString())).thenAnswer(invocation ->
                revoked.contains(invocation.getArgument(0)) ? 1L : 0L);

        String bearer = "Bearer " + tokenService.issue(
                new AuthenticatedUser(UUID.randomUUID(), User.Role.CUSTOMER));
        mvc.perform(post("/api/v1/auth/logout").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/movies").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsMissingTokenAndFailsClosedWhenRedisIsUnavailable() throws Exception {
        mvc.perform(post("/api/v1/auth/logout")).andExpect(status().isUnauthorized());

        @SuppressWarnings("unchecked")
        RedisCommands<String, String> commands = org.mockito.Mockito.mock(RedisCommands.class);
        when(connection.sync()).thenReturn(commands);
        when(commands.exists(anyString())).thenThrow(new RedisException("connection lost"));
        String bearer = "Bearer " + tokenService.issue(
                new AuthenticatedUser(UUID.randomUUID(), User.Role.CUSTOMER));
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isServiceUnavailable());
    }
}
