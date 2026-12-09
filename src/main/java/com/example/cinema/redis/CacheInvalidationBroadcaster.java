package com.example.cinema.redis;

/**
 * Broadcasts local L1 cache invalidations to peer API nodes in a horizontal cluster
 * so in-process Caffeine caches stay coherent across stateless replicas.
 */
public interface CacheInvalidationBroadcaster {

    CacheInvalidationBroadcaster NO_OP = new CacheInvalidationBroadcaster() {
        @Override
        public void publishEvict(String cacheName, Object key) {
            // No-op when single-node or cluster cache sync is disabled.
        }

        @Override
        public void publishClear(String cacheName) {
            // No-op when single-node or cluster cache sync is disabled.
        }
    };

    default void registerCache(TwoLevelCache cache) {
    }

    void publishEvict(String cacheName, Object key);

    void publishClear(String cacheName);
}
