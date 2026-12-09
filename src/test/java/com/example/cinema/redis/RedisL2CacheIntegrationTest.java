package com.example.cinema.redis;

import com.example.cinema.cache.BookedSeatCachePort;
import com.example.cinema.cache.CacheNames;
import com.example.cinema.modules.movie.business.AgeRating;
import com.example.cinema.modules.movie.business.MovieStatus;
import com.example.cinema.modules.movie.data.MovieEntity;
import com.example.cinema.modules.movie.data.SpringDataMovieRepository;
import com.example.cinema.modules.theater.business.AuditoriumStatus;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.ShowtimeStatus;
import com.example.cinema.modules.theater.data.AuditoriumEntity;
import com.example.cinema.modules.theater.data.AuditoriumJpaRepository;
import com.example.cinema.modules.theater.data.SeatEntity;
import com.example.cinema.modules.theater.data.SeatJpaRepository;
import com.example.cinema.modules.theater.data.ShowtimeEntity;
import com.example.cinema.modules.theater.data.ShowtimeJpaRepository;
import com.example.cinema.shared.events.BookingCancelledEvent;
import com.example.cinema.shared.events.BookingCreatedEvent;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = {
        "cinema.cache.l1.enabled=true",
        "cinema.cache.l2.enabled=true",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RedisL2CacheIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private BookedSeatCachePort bookedSeatCache;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private SpringDataMovieRepository movieRepository;

    @Autowired
    private AuditoriumJpaRepository auditoriumRepository;

    @Autowired
    private SeatJpaRepository seatRepository;

    @Autowired
    private ShowtimeJpaRepository showtimeRepository;

    @BeforeEach
    void resetCaches() {
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
        Set<String> keys = redisTemplate.keys("cinema:cache:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    @Test
    void cachesShowtimeScheduleAsJsonInRedisAndServesZeroDbQueriesAcrossNodes() throws Exception {
        Instant now = Instant.parse("2030-11-10T10:00:00Z");
        UUID movieId = UUID.randomUUID();
        UUID roomId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        Instant startsAt = LocalDate.of(2030, 11, 15).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(7200);

        movieRepository.save(new MovieEntity(movieId, "Redis L2 Movie", "Desc", 120, AgeRating.P,
                LocalDate.of(2030, 11, 1), null, MovieStatus.NOW_SHOWING, now, now, null));
        auditoriumRepository.save(new AuditoriumEntity(roomId, "Redis Room " + roomId,
                AuditoriumStatus.ACTIVE, null, now, now));
        showtimeRepository.save(new ShowtimeEntity(showtimeId, movieId, roomId, startsAt, startsAt.plusSeconds(8100),
                new BigDecimal("100000.00"), ShowtimeStatus.SCHEDULED, now, now));

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);

        // Cold call -> loads from PostgreSQL and populates L1 + Redis L2 JSON
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes")
                        .param("movieId", movieId.toString())
                        .param("date", "2030-11-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(showtimeId.toString()));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);

        // Clear ONLY local L1 Caffeine to simulate a second API node in the cluster
        TwoLevelCache scheduleCache = (TwoLevelCache) cacheManager.getCache(CacheNames.SHOWTIMES_BY_MOVIE_DATE);
        assertThat(scheduleCache).isNotNull();
        scheduleCache.getL1Cache().clear();

        // Verify JSON is stored in Redis L2 and second node serves 0 SQL queries
        Set<String> scheduleKeys = redisTemplate.keys("cinema:cache:v1:showtimes_by_movie_date:*");
        assertThat(scheduleKeys).isNotEmpty();
        String rawJson = redisTemplate.opsForValue().get(scheduleKeys.iterator().next());
        assertThat(rawJson).contains(showtimeId.toString()).contains("SCHEDULED");

        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes")
                        .param("movieId", movieId.toString())
                        .param("date", "2030-11-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(showtimeId.toString()));
        assertThat(stats.getPrepareStatementCount())
                .as("Cluster node with empty L1 must hit Redis L2 JSON with 0 PostgreSQL queries")
                .isZero();
    }

    @Test
    void cachesBookedSeatsInRedisSetAndUpdatesImmediatelyOnBookingEvents() throws Exception {
        Instant now = Instant.parse("2030-11-10T10:00:00Z");
        UUID movieId = UUID.randomUUID();
        UUID roomId = UUID.randomUUID();
        UUID seatA1 = UUID.randomUUID();
        UUID seatA2 = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        Instant startsAt = LocalDate.of(2030, 11, 16).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(3600);

        movieRepository.save(new MovieEntity(movieId, "Seat Set Movie", "Desc", 120, AgeRating.P,
                LocalDate.of(2030, 11, 1), null, MovieStatus.NOW_SHOWING, now, now, null));
        auditoriumRepository.save(new AuditoriumEntity(roomId, "Seat Set Room " + roomId,
                AuditoriumStatus.ACTIVE, null, now, now));
        seatRepository.saveAll(List.of(
                new SeatEntity(seatA1, roomId, "A", 1, SeatType.STANDARD),
                new SeatEntity(seatA2, roomId, "A", 2, SeatType.VIP)));
        showtimeRepository.save(new ShowtimeEntity(showtimeId, movieId, roomId, startsAt, startsAt.plusSeconds(8100),
                new BigDecimal("100000.00"), ShowtimeStatus.SCHEDULED, now, now));

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);

        // Cold call -> populates L1 layout + Redis Set for booked seats
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"))
                .andExpect(jsonPath("$[1].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(3);

        // Warm call -> 0 SQL queries (L1 layout + Redis Set booked seats!)
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount())
                .as("Warm /seats with L1 + Redis Set must hit 0 PostgreSQL queries")
                .isZero();

        // Publish BookingCreatedEvent -> seatA1 flips to BOOKED in Redis Set immediately (still 0 SQL!)
        UUID bookingId = UUID.randomUUID();
        eventPublisher.publishEvent(new BookingCreatedEvent(bookingId, showtimeId, List.of(seatA1)));

        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(seatA1.toString()))
                .andExpect(jsonPath("$[0].status").value("BOOKED"))
                .andExpect(jsonPath("$[1].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // Publish BookingCancelledEvent -> seatA1 returns to AVAILABLE in Redis Set immediately (0 SQL!)
        eventPublisher.publishEvent(new BookingCancelledEvent(bookingId, showtimeId, List.of(seatA1)));

        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // Evicting Redis showtime keys must invalidate in-process snapshot & payload cache too
        bookedSeatCache.evictShowtime(showtimeId);
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount())
                .as("After evicting Redis booked-seat keys, warm L1 layout reloads booked seats from PostgreSQL (1 SQL)")
                .isEqualTo(1);
    }

    @Test
    void coalescesConcurrentColdBookedSeatReadsToSingleDbLoad() throws Exception {
        UUID showtimeId = UUID.randomUUID();
        UUID seatId = UUID.randomUUID();
        AtomicInteger dbLoads = new AtomicInteger(0);

        int threads = 24;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Set<UUID>>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return bookedSeatCache.getOrLoad(showtimeId, () -> {
                        dbLoads.incrementAndGet();
                        try {
                            Thread.sleep(40);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return Set.of(seatId);
                    });
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Set<UUID>> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).containsExactly(seatId);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(dbLoads.get())
                .as("24 concurrent misses on booked seat Redis Set must trigger exactly 1 DB load")
                .isEqualTo(1);
    }
}
