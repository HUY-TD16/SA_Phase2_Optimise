package com.example.cinema.cluster;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cinema.cluster")
public class ClusterProperties {

    private String nodeId = "local";
    private boolean cacheSyncEnabled = true;
    private String cacheInvalidationChannel = "cinema:cluster:cache-invalidation";
    private boolean exposeNodeHeader = true;

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public boolean isCacheSyncEnabled() {
        return cacheSyncEnabled;
    }

    public void setCacheSyncEnabled(boolean cacheSyncEnabled) {
        this.cacheSyncEnabled = cacheSyncEnabled;
    }

    public String getCacheInvalidationChannel() {
        return cacheInvalidationChannel;
    }

    public void setCacheInvalidationChannel(String cacheInvalidationChannel) {
        this.cacheInvalidationChannel = cacheInvalidationChannel;
    }

    public boolean isExposeNodeHeader() {
        return exposeNodeHeader;
    }

    public void setExposeNodeHeader(boolean exposeNodeHeader) {
        this.exposeNodeHeader = exposeNodeHeader;
    }
}
