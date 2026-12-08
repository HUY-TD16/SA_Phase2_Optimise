package com.example.cinema.redis.stream;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cinema.streams")
public class RedisStreamProperties {

    private boolean enabled = true;
    private String eventsStreamKey = "cinema:stream:booking-events";
    private String requestsStreamKey = "cinema:stream:booking-requests";
    private String dlqStreamKey = "cinema:stream:booking-dlq";
    private String statusKeyPrefix = "cinema:async:booking";
    private String consumerGroup = "cinema-workers";
    private long maxStreamLength = 10_000L;
    private int pollBatchSize = 20;
    private Duration pollInterval = Duration.ofMillis(100);
    private Duration statusTtl = Duration.ofMinutes(10);
    private int maxDeliveryAttempts = 3;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getEventsStreamKey() {
        return eventsStreamKey;
    }

    public void setEventsStreamKey(String eventsStreamKey) {
        this.eventsStreamKey = eventsStreamKey;
    }

    public String getRequestsStreamKey() {
        return requestsStreamKey;
    }

    public void setRequestsStreamKey(String requestsStreamKey) {
        this.requestsStreamKey = requestsStreamKey;
    }

    public String getDlqStreamKey() {
        return dlqStreamKey;
    }

    public void setDlqStreamKey(String dlqStreamKey) {
        this.dlqStreamKey = dlqStreamKey;
    }

    public String getStatusKeyPrefix() {
        return statusKeyPrefix;
    }

    public void setStatusKeyPrefix(String statusKeyPrefix) {
        this.statusKeyPrefix = statusKeyPrefix;
    }

    public String getConsumerGroup() {
        return consumerGroup;
    }

    public void setConsumerGroup(String consumerGroup) {
        this.consumerGroup = consumerGroup;
    }

    public long getMaxStreamLength() {
        return maxStreamLength;
    }

    public void setMaxStreamLength(long maxStreamLength) {
        this.maxStreamLength = maxStreamLength;
    }

    public int getPollBatchSize() {
        return pollBatchSize;
    }

    public void setPollBatchSize(int pollBatchSize) {
        this.pollBatchSize = pollBatchSize;
    }

    public Duration getPollInterval() {
        return pollInterval;
    }

    public void setPollInterval(Duration pollInterval) {
        this.pollInterval = pollInterval;
    }

    public Duration getStatusTtl() {
        return statusTtl;
    }

    public void setStatusTtl(Duration statusTtl) {
        this.statusTtl = statusTtl;
    }

    public int getMaxDeliveryAttempts() {
        return maxDeliveryAttempts;
    }

    public void setMaxDeliveryAttempts(int maxDeliveryAttempts) {
        this.maxDeliveryAttempts = maxDeliveryAttempts;
    }
}
