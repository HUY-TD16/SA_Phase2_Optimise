package com.example.cinema.shared.api;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class SlowRequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(SlowRequestLoggingFilter.class);

    private final long thresholdMs;
    private final MeterRegistry meterRegistry;

    public SlowRequestLoggingFilter(
            @Value("${cinema.observability.slow-request-ms:250}") long thresholdMs,
            ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        this.thresholdMs = thresholdMs;
        this.meterRegistry = meterRegistryProvider.getIfAvailable();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain
    ) throws ServletException, IOException {
        long startNs = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            if (durationMs >= thresholdMs) {
                log.warn("Slow request method={} uri={} status={} durationMs={}",
                        request.getMethod(), request.getRequestURI(), response.getStatus(), durationMs);
                if (meterRegistry != null) {
                    meterRegistry.counter("http.server.slow_requests", "method", request.getMethod()).increment();
                }
            }
        }
    }
}
