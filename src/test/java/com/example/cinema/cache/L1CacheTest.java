package com.example.cinema.cache;

import com.example.cinema.modules.booking.business.BookingRepository;
import com.example.cinema.modules.identity.business.UserRepository;
import com.example.cinema.modules.movie.business.AgeRating;
import com.example.cinema.modules.movie.business.Movie;
import com.example.cinema.modules.movie.business.MovieField;
import com.example.cinema.modules.movie.business.MoviePage;
import com.example.cinema.modules.movie.business.MovieRepository;
import com.example.cinema.modules.movie.business.MovieService;
import com.example.cinema.modules.movie.business.MovieStatus;
import com.example.cinema.modules.theater.business.Auditorium;
import com.example.cinema.modules.theater.business.AuditoriumRepository;
import com.example.cinema.modules.theater.business.AuditoriumService;
import com.example.cinema.modules.theater.business.AuditoriumSlice;
import com.example.cinema.modules.theater.business.AuditoriumStatus;
import com.example.cinema.modules.theater.business.CreateAuditoriumCommand;
import com.example.cinema.modules.theater.business.CreateShowtimeCommand;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatRepository;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.Showtime;
import com.example.cinema.modules.theater.business.ShowtimeRepository;
import com.example.cinema.modules.theater.business.ShowtimeService;
import com.example.cinema.modules.theater.business.ShowtimeStatus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Ticker;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState",
        "cinema.cache.l1.enabled=true",
        "cinema.cache.l1.movies-active.ttl=60s",
        "cinema.cache.l1.movie-detail.ttl=5m",
        "cinema.cache.l1.movie-detail.maximum-size=2"
})
@ActiveProfiles("test")
@Import(L1CacheTest.CacheTestConfig.class)
class L1CacheTest {

    private static final Instant NOW = Instant.parse("2030-10-23T10:00:00Z");

    @Autowired
    private MovieService movieService;

    @Autowired
    private AuditoriumService auditoriumService;

    @Autowired
    private ShowtimeService showtimeService;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private MutableTicker ticker;

    @MockitoBean(name = "jpaMovieRepository")
    private MovieRepository movieRepository;

    @MockitoBean(name = "userRepositoryAdapter")
    private UserRepository userRepository;

    @MockitoBean(name = "auditoriumRepositoryAdapter")
    private AuditoriumRepository auditoriumRepository;

    @MockitoBean(name = "seatRepositoryAdapter")
    private SeatRepository seatRepository;

    @MockitoBean(name = "showtimeRepositoryAdapter")
    private ShowtimeRepository showtimeRepository;

    @MockitoBean(name = "bookingRepositoryAdapter")
    private BookingRepository bookingRepository;

    static class MutableTicker implements Ticker {
        private final AtomicLong nanos = new AtomicLong(0);

        @Override
        public long read() {
            return nanos.get();
        }

        void advance(Duration duration) {
            nanos.addAndGet(duration.toNanos());
        }
    }

    @TestConfiguration
    static class CacheTestConfig {
        @Bean
        MutableTicker mutableTicker() {
            return new MutableTicker();
        }

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @BeforeEach
    void clearCaches() {
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
    }

    @Test
    void recordsCacheHitMissAndExpiresAfterTtl() {
        Movie movie = sampleMovie(UUID.randomUUID(), "Dune");
        when(movieRepository.findUndeleted(1, 20, MovieStatus.NOW_SHOWING))
                .thenReturn(new MoviePage(List.of(movie), 1));

        Cache<Object, Object> nativeCache = nativeCache(CacheNames.MOVIES_ACTIVE);
        long hitsBefore = nativeCache.stats().hitCount();
        long missesBefore = nativeCache.stats().missCount();

        // 1st call -> cache miss
        assertThat(movieService.list(1, 20, MovieStatus.NOW_SHOWING).getItems()).hasSize(1);
        // 2nd call -> cache hit (no DB call)
        assertThat(movieService.list(1, 20, MovieStatus.NOW_SHOWING).getItems()).hasSize(1);
        verify(movieRepository, times(1)).findUndeleted(1, 20, MovieStatus.NOW_SHOWING);
        assertThat(nativeCache.stats().missCount() - missesBefore).isEqualTo(1);
        assertThat(nativeCache.stats().hitCount() - hitsBefore).isEqualTo(1);

        // Advance past 60s TTL -> must miss and reload from repository
        ticker.advance(Duration.ofSeconds(61));
        assertThat(movieService.list(1, 20, MovieStatus.NOW_SHOWING).getItems()).hasSize(1);
        verify(movieRepository, times(2)).findUndeleted(1, 20, MovieStatus.NOW_SHOWING);
    }

    @Test
    void enforcesMaximumSizeEvictionPolicy() {
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();
        UUID id3 = UUID.randomUUID();
        when(movieRepository.findUndeletedById(id1)).thenReturn(Optional.of(sampleMovie(id1, "M1")));
        when(movieRepository.findUndeletedById(id2)).thenReturn(Optional.of(sampleMovie(id2, "M2")));
        when(movieRepository.findUndeletedById(id3)).thenReturn(Optional.of(sampleMovie(id3, "M3")));

        movieService.getById(id1);
        movieService.getById(id2);
        movieService.getById(id3);

        Cache<Object, Object> nativeCache = nativeCache(CacheNames.MOVIE_DETAIL);
        nativeCache.cleanUp();

        assertThat(nativeCache.estimatedSize()).isLessThanOrEqualTo(2);
        assertThat(nativeCache.stats().evictionCount()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void evictsMovieCachesOnAdminCreateUpdateAndSoftDelete() {
        UUID movieId = UUID.randomUUID();
        Movie original = sampleMovie(movieId, "Original Title");
        Movie updated = sampleMovie(movieId, "Updated Title");

        when(movieRepository.findUndeletedById(movieId))
                .thenReturn(Optional.of(original))
                .thenReturn(Optional.of(updated))
                .thenReturn(Optional.empty());
        when(movieRepository.findUndeleted(1, 20, null))
                .thenReturn(new MoviePage(List.of(original), 1))
                .thenReturn(new MoviePage(List.of(updated), 1))
                .thenReturn(new MoviePage(List.of(), 0));
        when(movieRepository.findUndeletedByIdForUpdate(movieId))
                .thenReturn(Optional.of(original))
                .thenReturn(Optional.of(updated));
        when(movieRepository.save(any(Movie.class))).thenAnswer(inv -> inv.getArgument(0));

        // Warm caches
        assertThat(movieService.getById(movieId).orElseThrow().getTitle()).isEqualTo("Original Title");
        assertThat(movieService.list(1, 20, null).getItems().get(0).getTitle()).isEqualTo("Original Title");

        // Admin update must evict both detail and active list caches
        movieService.update(movieId, "Updated Title", null, null, null, null, null, null, Set.of(MovieField.TITLE));
        assertThat(movieService.getById(movieId).orElseThrow().getTitle()).isEqualTo("Updated Title");
        assertThat(movieService.list(1, 20, null).getItems().get(0).getTitle()).isEqualTo("Updated Title");

        // Admin soft delete must evict caches immediately
        assertThat(movieService.softDelete(movieId)).isTrue();
        assertThat(movieService.getById(movieId)).isEmpty();
        assertThat(movieService.list(1, 20, null).getItems()).isEmpty();
    }

    @Test
    void evictsAuditoriumAndShowtimeCachesOnAdminMutations() {
        UUID roomId = UUID.randomUUID();
        Auditorium room = new Auditorium(roomId, "Room 01", AuditoriumStatus.ACTIVE, null, NOW, NOW);
        Seat seat = new Seat(UUID.randomUUID(), roomId, "A", 1, SeatType.STANDARD);

        when(auditoriumRepository.findActive(0, 20))
                .thenReturn(new AuditoriumSlice(List.of(room), 1, 1))
                .thenReturn(new AuditoriumSlice(List.of(), 0, 0));
        when(seatRepository.findByAuditoriumIds(List.of(roomId))).thenReturn(Map.of(roomId, List.of(seat)));
        when(auditoriumRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room));
        when(showtimeRepository.existsFutureByAuditoriumId(roomId, NOW)).thenReturn(false);
        when(auditoriumRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditoriumRepository.existsByName(any())).thenReturn(false);
        when(seatRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        // Warm auditorium page cache
        assertThat(auditoriumService.findActivePage(0, 20).items()).hasSize(1);
        assertThat(auditoriumService.findActivePage(0, 20).items()).hasSize(1);
        verify(auditoriumRepository, times(1)).findActive(0, 20);

        // Soft delete evicts auditorium page cache
        auditoriumService.softDelete(roomId);
        assertThat(auditoriumService.findActivePage(0, 20).items()).isEmpty();
        verify(auditoriumRepository, times(2)).findActive(0, 20);

        // Create auditorium also evicts auditorium page cache
        auditoriumService.create(new CreateAuditoriumCommand(
                "Room 02", List.of(new CreateAuditoriumCommand.SeatDefinition("A", 1, 2, SeatType.STANDARD))));
        auditoriumService.findActivePage(0, 20);
        verify(auditoriumRepository, times(3)).findActive(0, 20);

        // Showtime schedule & detail caches evicted on create and cancel
        UUID movieId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        Instant from = Instant.parse("2030-10-23T00:00:00Z");
        Instant to = Instant.parse("2030-10-24T00:00:00Z");
        Showtime scheduled = new Showtime(showtimeId, movieId, roomId, NOW.plusSeconds(3600), NOW.plusSeconds(11700),
                new BigDecimal("90000.00"), ShowtimeStatus.SCHEDULED, NOW, NOW);

        when(showtimeRepository.findScheduledByMovieIdAndStartsAtBetween(movieId, from, to))
                .thenReturn(List.of(scheduled))
                .thenReturn(List.of());
        when(showtimeRepository.findById(showtimeId))
                .thenReturn(Optional.of(scheduled))
                .thenReturn(Optional.of(new Showtime(showtimeId, movieId, roomId, NOW.plusSeconds(3600),
                        NOW.plusSeconds(11700), new BigDecimal("90000.00"), ShowtimeStatus.CANCELLED, NOW, NOW)));
        when(showtimeRepository.findByIdForUpdate(showtimeId)).thenReturn(Optional.of(scheduled));
        when(showtimeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(showtimeRepository.existsOverlapping(any(), any(), any())).thenReturn(false);
        when(movieRepository.findForShowtimeById(movieId))
                .thenReturn(Optional.of(new com.example.cinema.modules.movie.business.MovieForShowtime(movieId, "M", 120)));

        // Warm showtime schedule & detail caches
        assertThat(showtimeService.findScheduledByMovieIdAndStartsAtBetween(movieId, from, to)).hasSize(1);
        assertThat(showtimeService.findScheduledByMovieIdAndStartsAtBetween(movieId, from, to)).hasSize(1);
        assertThat(showtimeService.findById(showtimeId).status()).isEqualTo(ShowtimeStatus.SCHEDULED);
        verify(showtimeRepository, times(1)).findScheduledByMovieIdAndStartsAtBetween(movieId, from, to);

        // Cancel evicts both schedule list and detail caches
        showtimeService.cancel(showtimeId);
        assertThat(showtimeService.findScheduledByMovieIdAndStartsAtBetween(movieId, from, to)).isEmpty();
        assertThat(showtimeService.findById(showtimeId).status()).isEqualTo(ShowtimeStatus.CANCELLED);
        verify(showtimeRepository, times(2)).findScheduledByMovieIdAndStartsAtBetween(movieId, from, to);

        // Create evicts schedule list cache
        showtimeService.create(new CreateShowtimeCommand(movieId, roomId, NOW.plusSeconds(20000), new BigDecimal("90000.00")));
        showtimeService.findScheduledByMovieIdAndStartsAtBetween(movieId, from, to);
        verify(showtimeRepository, times(3)).findScheduledByMovieIdAndStartsAtBetween(movieId, from, to);
    }

    @Test
    void preventsCacheStampedeOnConcurrentMisses() throws Exception {
        UUID hotMovieId = UUID.randomUUID();
        Movie hotMovie = sampleMovie(hotMovieId, "Hot Blockbuster");
        AtomicInteger dbLoadCount = new AtomicInteger(0);

        when(movieRepository.findUndeletedById(hotMovieId)).thenAnswer(invocation -> {
            dbLoadCount.incrementAndGet();
            Thread.sleep(50);
            return Optional.of(hotMovie);
        });

        int concurrency = 32;
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<Optional<Movie>>> futures = new ArrayList<>(concurrency);
            for (int i = 0; i < concurrency; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return movieService.getById(hotMovieId);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<Optional<Movie>> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS))
                        .isPresent()
                        .get()
                        .extracting(Movie::getTitle)
                        .isEqualTo("Hot Blockbuster");
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(dbLoadCount.get())
                .as("sync=true must coalesce 32 concurrent misses into a single repository load")
                .isEqualTo(1);
    }

    private Cache<Object, Object> nativeCache(String name) {
        CaffeineCache cache = (CaffeineCache) cacheManager.getCache(name);
        assertThat(cache).isNotNull();
        return cache.getNativeCache();
    }

    private static Movie sampleMovie(UUID id, String title) {
        return new Movie(
                id,
                title,
                "Description",
                120,
                AgeRating.P,
                LocalDate.of(2026, 10, 1),
                null,
                MovieStatus.NOW_SHOWING,
                NOW,
                NOW,
                null
        );
    }
}
