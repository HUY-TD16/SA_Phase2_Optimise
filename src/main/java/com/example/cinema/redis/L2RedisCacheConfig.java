package com.example.cinema.redis;

import com.example.cinema.cache.BookedSeatCachePort;
import com.example.cinema.cache.CacheNames;
import com.example.cinema.cache.L1CacheConfig;
import com.example.cinema.cache.L1CacheProperties;
import com.example.cinema.cache.SeatHoldPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Ticker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
@ConditionalOnProperty(name = "cinema.cache.l2.enabled", havingValue = "true")
@EnableConfigurationProperties({L2CacheProperties.class, SeatHoldProperties.class})
public class L2RedisCacheConfig {

    private static final List<String> ALL_CACHE_NAMES = List.of(
            CacheNames.MOVIES_ACTIVE,
            CacheNames.MOVIE_DETAIL,
            CacheNames.MOVIE_SCHEDULING,
            CacheNames.AUDITORIUM_ACTIVE_PAGE,
            CacheNames.AUDITORIUM_SEAT_LAYOUT,
            CacheNames.SHOWTIME_AUDITORIUM,
            CacheNames.SHOWTIMES_BY_MOVIE_DATE,
            CacheNames.SHOWTIME_DETAIL
    );

    @Bean
    public RedisCircuitBreaker redisCircuitBreaker(L2CacheProperties properties) {
        return new RedisCircuitBreaker(properties.getCircuitBreakerOpenDuration());
    }

    @Bean
    public RedisCacheCodec redisCacheCodec(ObjectMapper objectMapper) {
        return new RedisCacheCodec(objectMapper);
    }

    @Bean
    @Primary
    public CacheManager twoLevelCacheManager(
            L1CacheProperties l1Properties,
            L2CacheProperties l2Properties,
            StringRedisTemplate stringRedisTemplate,
            RedisCacheCodec codec,
            RedisCircuitBreaker circuitBreaker,
            ObjectProvider<Ticker> tickerProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<CacheInvalidationBroadcaster> broadcasterProvider
    ) {
        Map<String, CaffeineCache> l1Caches = l1Properties.isEnabled()
                ? L1CacheConfig.buildL1Caches(l1Properties, tickerProvider.getIfAvailable(Ticker::systemTicker))
                : Map.of();

        CacheInvalidationBroadcaster broadcaster = broadcasterProvider.getIfAvailable(() -> CacheInvalidationBroadcaster.NO_OP);
        MeterRegistry meterRegistry = meterRegistryProvider.getIfAvailable();
        List<Cache> caches = new ArrayList<>(ALL_CACHE_NAMES.size());
        for (String cacheName : ALL_CACHE_NAMES) {
            CaffeineCache l1 = l1Caches.get(cacheName);
            if (l1 != null && meterRegistry != null) {
                CaffeineCacheMetrics.monitor(meterRegistry, l1.getNativeCache(), cacheName);
            }
            TwoLevelCache cache = new TwoLevelCache(
                    cacheName,
                    l1,
                    stringRedisTemplate,
                    codec,
                    l2Properties,
                    circuitBreaker,
                    broadcaster
            );
            broadcaster.registerCache(cache);
            caches.add(cache);
        }

        SimpleCacheManager cacheManager = new SimpleCacheManager();
        cacheManager.setCaches(caches);
        return cacheManager;
    }

    @Bean
    public BookedSeatCachePort redisBookedSeatCacheAdapter(
            StringRedisTemplate stringRedisTemplate,
            L2CacheProperties l2Properties,
            RedisCircuitBreaker circuitBreaker
    ) {
        return new RedisBookedSeatCacheAdapter(stringRedisTemplate, l2Properties, circuitBreaker);
    }

    @Bean
    public SeatHoldPort redisSeatHoldService(
            StringRedisTemplate stringRedisTemplate,
            SeatHoldProperties seatHoldProperties,
            RedisCircuitBreaker circuitBreaker
    ) {
        return new RedisSeatHoldService(stringRedisTemplate, seatHoldProperties, circuitBreaker);
    }

    @Bean
    public BookingSeatCacheEventListener bookingSeatCacheEventListener(
            BookedSeatCachePort bookedSeatCachePort,
            SeatHoldPort seatHoldPort
    ) {
        return new BookingSeatCacheEventListener(bookedSeatCachePort, seatHoldPort);
    }
}
