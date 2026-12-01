package com.example.cinema.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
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

    @Bean
    @ConditionalOnProperty(name = "cinema.cache.l1.enabled", havingValue = "true", matchIfMissing = true)
    public CacheManager l1CacheManager(L1CacheProperties properties, ObjectProvider<Ticker> tickerProvider) {
        Ticker ticker = tickerProvider.getIfAvailable(Ticker::systemTicker);
        SimpleCacheManager cacheManager = new SimpleCacheManager();
        cacheManager.setCaches(List.of(
                buildCache(CacheNames.MOVIES_ACTIVE, properties.getMoviesActive(), ticker),
                buildCache(CacheNames.MOVIE_DETAIL, properties.getMovieDetail(), ticker),
                buildCache(CacheNames.MOVIE_SCHEDULING, properties.getMovieScheduling(), ticker),
                buildCache(CacheNames.AUDITORIUM_ACTIVE_PAGE, properties.getAuditoriumActivePage(), ticker),
                buildCache(CacheNames.AUDITORIUM_SEAT_LAYOUT, properties.getAuditoriumSeatLayout(), ticker),
                buildCache(CacheNames.SHOWTIME_AUDITORIUM, properties.getShowtimeAuditorium(), ticker),
                buildCache(CacheNames.SHOWTIMES_BY_MOVIE_DATE, properties.getShowtimesByMovieDate(), ticker),
                buildCache(CacheNames.SHOWTIME_DETAIL, properties.getShowtimeDetail(), ticker)
        ));
        return cacheManager;
    }

    @Bean
    @ConditionalOnProperty(name = "cinema.cache.l1.enabled", havingValue = "false")
    public CacheManager noOpCacheManager() {
        return new NoOpCacheManager();
    }

    private CaffeineCache buildCache(String name, L1CacheProperties.CacheSpec spec, Ticker ticker) {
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
