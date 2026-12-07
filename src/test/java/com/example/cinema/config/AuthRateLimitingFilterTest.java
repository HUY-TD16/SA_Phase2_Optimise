package com.example.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthRateLimitingFilterTest {
    private final BucketConfiguration configuration = BucketConfiguration.builder()
            .addLimit(Bandwidth.builder().capacity(10).refillIntervally(10, Duration.ofMinutes(1)).build())
            .build();

    @SuppressWarnings("unchecked")
    private final LettuceBasedProxyManager<byte[]> manager = mock(LettuceBasedProxyManager.class);
    private final AuthRateLimitingFilter filter = new AuthRateLimitingFilter(manager, configuration, new ObjectMapper());

    @Test
    void blocksEleventhLoginWithRetryAfterAndKeepsBucketsPerIpAndEndpoint() throws Exception {
        Map<String, BucketProxy> buckets = new HashMap<>();
        when(manager.getProxy(any(byte[].class), any(Supplier.class))).thenAnswer(invocation -> {
            byte[] key = invocation.getArgument(0);
            return buckets.computeIfAbsent(new String(key, StandardCharsets.UTF_8), ignored -> {
                Bucket local = Bucket.builder().addLimit(configuration.getBandwidths()[0]).build();
                BucketProxy proxy = mock(BucketProxy.class);
                when(proxy.tryConsumeAndReturnRemaining(1)).thenAnswer(call -> local.tryConsumeAndReturnRemaining(1));
                return proxy;
            });
        });

        for (int i = 0; i < 10; i++) {
            assertThat(send("POST", "/api/v1/auth/login", "192.0.2.1", null).getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse blocked = send("POST", "/api/v1/auth/login", "192.0.2.1", "203.0.113.9");
        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getHeader("Retry-After")).isNotBlank();
        assertThat(Long.parseLong(blocked.getHeader("Retry-After"))).isBetween(1L, 60L);
        assertThat(blocked.getContentAsString()).contains("RATE_LIMITED");

        assertThat(send("POST", "/api/v1/auth/login", "192.0.2.2", null).getStatus()).isEqualTo(200);
        assertThat(send("POST", "/api/v1/auth/register", "192.0.2.1", null).getStatus()).isEqualTo(200);
        assertThat(send("GET", "/api/v1/auth/login", "192.0.2.1", null).getStatus()).isEqualTo(200);
    }

    @Test
    void returnsServiceUnavailableWhenRedisCannotCheckLimit() throws Exception {
        when(manager.getProxy(any(byte[].class), any(Supplier.class)))
                .thenThrow(new IllegalStateException("Redis unavailable"));

        MockHttpServletResponse response = send("POST", "/api/v1/auth/login", "192.0.2.1", null);
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("RATE_LIMIT_UNAVAILABLE");
    }

    private MockHttpServletResponse send(String method, String path, String ip, String forwardedFor) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(ip);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
