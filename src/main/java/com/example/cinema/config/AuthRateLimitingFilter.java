package com.example.cinema.config;

import com.example.cinema.shared.api.ErrorResponse;
import com.example.cinema.shared.api.RequestIdFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

final class AuthRateLimitingFilter extends OncePerRequestFilter {
    private final LettuceBasedProxyManager<byte[]> manager;
    private final BucketConfiguration configuration;
    private final ObjectMapper mapper;

    AuthRateLimitingFilter(LettuceBasedProxyManager<byte[]> manager,
                           BucketConfiguration configuration, ObjectMapper mapper) {
        this.manager = manager;
        this.configuration = configuration;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !"POST".equals(request.getMethod()) ||
                (!"/api/v1/auth/login".equals(path) && !"/api/v1/auth/register".equals(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Use the socket peer address. X-Forwarded-For is untrusted unless a trusted proxy normalizes it.
        String key = "auth-rate:" + request.getRequestURI() + ":" + request.getRemoteAddr();
        ConsumptionProbe probe;
        try {
            probe = manager.getProxy(key.getBytes(StandardCharsets.UTF_8), () -> configuration)
                    .tryConsumeAndReturnRemaining(1);
        } catch (RuntimeException unavailable) {
            response.setStatus(503);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getOutputStream(), ErrorResponse.of(
                    "RATE_LIMIT_UNAVAILABLE", "Authentication is temporarily unavailable", RequestIdFilter.get(request)));
            return;
        }
        if (!probe.isConsumed()) {
            long seconds = Math.max(1, (probe.getNanosToWaitForRefill() + 999_999_999L) / 1_000_000_000L);
            response.setStatus(429);
            response.setHeader("Retry-After", Long.toString(seconds));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getOutputStream(), ErrorResponse.of(
                    "RATE_LIMITED", "Too many authentication requests", RequestIdFilter.get(request)));
            return;
        }
        chain.doFilter(request, response);
    }
}
