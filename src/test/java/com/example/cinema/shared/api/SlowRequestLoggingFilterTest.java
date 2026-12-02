package com.example.cinema.shared.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SlowRequestLoggingFilterTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<MeterRegistry> providerOf(MeterRegistry registry) {
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(registry);
        return provider;
    }

    @Test
    void incrementsSlowRequestCounterWhenThresholdExceeded() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SlowRequestLoggingFilter filter = new SlowRequestLoggingFilter(0L, providerOf(registry));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        assertThat(registry.counter("http.server.slow_requests", "method", "GET").count()).isEqualTo(1.0);
    }

    @Test
    void skipsSlowRequestCounterWhenBelowThreshold() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SlowRequestLoggingFilter filter = new SlowRequestLoggingFilter(60_000L, providerOf(registry));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/bookings");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {};

        filter.doFilter(request, response, chain);

        assertThat(registry.find("http.server.slow_requests").counter()).isNull();
    }
}
