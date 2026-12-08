package com.example.cinema.cluster;

import com.example.cinema.config.RuntimeInfoContributor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.info.Info;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class NginxClusterConfigTest {

    @Test
    void nodeIdentityFilterExposesConfiguredNodeHeader() throws Exception {
        NodeIdentityFilter filter = new NodeIdentityFilter("api-2");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getHeader(NodeIdentityFilter.HEADER)).isEqualTo("api-2");
    }

    @Test
    @SuppressWarnings("unchecked")
    void runtimeInfoContributorReportsClusterNodeId() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("cinema.cluster.node-id", "api-3");
        Info.Builder builder = new Info.Builder();
        new RuntimeInfoContributor(env).contribute(builder);

        Map<String, Object> runtime = (Map<String, Object>) builder.build().getDetails().get("runtime");
        assertThat(runtime).containsEntry("nodeId", "api-3");
    }

    @Test
    void nginxLoadBalancerConfigDefinesLeastConnGzipHealthAndSafeFailover() throws Exception {
        String nginxConf = Files.readString(Path.of("infra/nginx.conf"));

        assertThat(nginxConf)
                .contains("least_conn;")
                .contains("keepalive 128;")
                .contains("gzip on;")
                .contains("server api:8080")
                .contains("server api-2:8080")
                .contains("server api-3:8080")
                .contains("location = /nginx-health")
                .contains("proxy_set_header Accept-Encoding \"\";")
                .contains("proxy_next_upstream error timeout http_502 http_503 http_504;")
                .contains("add_header X-Upstream-Addr $upstream_addr always;")
                .doesNotContain("non_idempotent");
    }

    @Test
    void composeAndPrometheusConfigureThreeStatelessNodesBehindNginx() throws Exception {
        String compose = Files.readString(Path.of("compose.yaml"));
        String prometheus = Files.readString(Path.of("infra/prometheus.yml"));

        assertThat(compose)
                .contains("max_connections=200")
                .contains("api:")
                .contains("api-2:")
                .contains("api-3:")
                .contains("CINEMA_NODE_ID: api-1")
                .contains("CINEMA_NODE_ID: api-2")
                .contains("CINEMA_NODE_ID: api-3")
                .contains("SERVER_COMPRESSION_ENABLED: ${SERVER_COMPRESSION_ENABLED:-false}")
                .contains("SERVER_FORWARD_HEADERS_STRATEGY: ${SERVER_FORWARD_HEADERS_STRATEGY:-native}")
                .contains("nginx:")
                .contains("./infra/nginx.conf:/etc/nginx/nginx.conf:ro")
                .contains("/nginx-health");

        assertThat(prometheus)
                .contains("\"api:8080\"")
                .contains("\"api-2:8080\"")
                .contains("\"api-3:8080\"");
    }
}
