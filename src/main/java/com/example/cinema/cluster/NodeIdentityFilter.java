package com.example.cinema.cluster;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Exposes the stateless API replica identifier on every response so load balancing
 * across Nginx upstream nodes can be observed and verified directly.
 */
public class NodeIdentityFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Cinema-Node";

    private final String nodeId;

    public NodeIdentityFilter(String nodeId) {
        this.nodeId = (nodeId == null || nodeId.isBlank()) ? "local" : nodeId.trim();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain
    ) throws ServletException, IOException {
        response.setHeader(HEADER, nodeId);
        chain.doFilter(request, response);
    }
}
