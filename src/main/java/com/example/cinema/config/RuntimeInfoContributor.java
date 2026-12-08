package com.example.cinema.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class RuntimeInfoContributor implements InfoContributor {

    private final Environment env;

    public RuntimeInfoContributor(Environment env) {
        this.env = env;
    }

    @Override
    public void contribute(Info.Builder builder) {
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("javaVersion", System.getProperty("java.version"));
        runtime.put("processors", Runtime.getRuntime().availableProcessors());
        runtime.put("maxHeapMb", Runtime.getRuntime().maxMemory() / (1024 * 1024));
        runtime.put("virtualThreads", env.getProperty("spring.threads.virtual.enabled", Boolean.class, false));
        runtime.put("hikariMaxPool", env.getProperty("spring.datasource.hikari.maximum-pool-size", Integer.class, 10));
        runtime.put("hikariConnectionTimeoutMs", env.getProperty("spring.datasource.hikari.connection-timeout", Long.class, 30000L));
        runtime.put("jdbcBatchSize", env.getProperty("spring.jpa.properties.hibernate.jdbc.batch_size", Integer.class, 0));
        runtime.put("jdbcOrderInserts", env.getProperty("spring.jpa.properties.hibernate.order_inserts", Boolean.class, false));
        runtime.put("compressionEnabled", env.getProperty("server.compression.enabled", Boolean.class, false));
        runtime.put("nodeId", env.getProperty("cinema.cluster.node-id", "local"));
        builder.withDetail("runtime", runtime);
    }
}
