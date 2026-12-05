package com.example.cinema.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.NoOpCacheManager;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
@EnableCaching(order = Ordered.LOWEST_PRECEDENCE - 10)
@EnableConfigurationProperties(L1CacheProperties.class)
public class L1CacheConfig {

    public static Map<String, CaffeineCache> buildL1Caches(L1CacheProperties properties, Ticker ticker) {
        Map<String, CaffeineCache> caches = new LinkedHashMap<>();
        caches.put(CacheNames.MOVIES_ACTIVE, buildCache(CacheNames.MOVIES_ACTIVE, properties.getMoviesActive(), ticker));
        caches.put(CacheNames.MOVIE_DETAIL, buildCache(CacheNames.MOVIE_DETAIL, properties.getMovieDetail(), ticker));
        caches.put(CacheNames.MOVIE_SCHEDULING, buildCache(CacheNames.MOVIE_SCHEDULING, properties.getMovieScheduling(), ticker));
        caches.put(CacheNames.AUDITORIUM_ACTIVE_PAGE, buildCache(CacheNames.AUDITORIUM_ACTIVE_PAGE, properties.getAuditoriumActivePage(), ticker));
        caches.put(CacheNames.AUDITORIUM_SEAT_LAYOUT, buildCache(CacheNames.AUDITORIUM_SEAT_LAYOUT, properties.getAuditoriumSeatLayout(), ticker));
        caches.put(CacheNames.SHOWTIME_AUDITORIUM, buildCache(CacheNames.SHOWTIME_AUDITORIUM, properties.getShowtimeAuditorium(), ticker));
        caches.put(CacheNames.SHOWTIMES_BY_MOVIE_DATE, buildCache(CacheNames.SHOWTIMES_BY_MOVIE_DATE, properties.getShowtimesByMovieDate(), ticker));
        caches.put(CacheNames.SHOWTIME_DETAIL, buildCache(CacheNames.SHOWTIME_DETAIL, properties.getShowtimeDetail(), ticker));
        return caches;
    }

    @Bean
    @ConditionalOnMissingBean(CacheManager.class)
    @ConditionalOnProperty(name = "cinema.cache.l2.enabled", havingValue = "false", matchIfMissing = true)
    public CacheManager l1OnlyOrNoOpCacheManager(L1CacheProperties properties, ObjectProvider<Ticker> tickerProvider) {
        if (!properties.isEnabled()) {
            return new NoOpCacheManager();
        }
        Ticker ticker = tickerProvider.getIfAvailable(Ticker::systemTicker);
        SimpleCacheManager cacheManager = new SimpleCacheManager();
        cacheManager.setCaches(List.copyOf(buildL1Caches(properties, ticker).values()));
        return cacheManager;
    }

    private static CaffeineCache buildCache(String name, L1CacheProperties.CacheSpec spec, Ticker ticker) {
        return new CaffeineCache(
                name,
                Caffeine.newBuilder()
                        .expireAfterWrite(spec.getTtl())
                        .maximumSize(spec.getMaximumSize())
                        .ticker(ticker)
                        .recordStats()
                        .build()
        );
    }
}
