package com.example.cinema.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.info.Info;
import org.springframework.mock.env.MockEnvironment;

class RuntimeInfoContributorTest {

    @Test
    @SuppressWarnings("unchecked")
    void contributesRuntimeTuningDetails() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.threads.virtual.enabled", "true")
                .withProperty("spring.datasource.hikari.maximum-pool-size", "30")
                .withProperty("spring.datasource.hikari.connection-timeout", "3000")
                .withProperty("spring.jpa.properties.hibernate.jdbc.batch_size", "25")
                .withProperty("spring.jpa.properties.hibernate.order_inserts", "true")
                .withProperty("server.compression.enabled", "true");

        Info.Builder builder = new Info.Builder();
        new RuntimeInfoContributor(env).contribute(builder);
        Map<String, Object> runtime = (Map<String, Object>) builder.build().getDetails().get("runtime");

        assertThat(runtime)
                .containsEntry("virtualThreads", true)
                .containsEntry("hikariMaxPool", 30)
                .containsEntry("hikariConnectionTimeoutMs", 3000L)
                .containsEntry("jdbcBatchSize", 25)
                .containsEntry("jdbcOrderInserts", true)
                .containsEntry("compressionEnabled", true);
    }
}
