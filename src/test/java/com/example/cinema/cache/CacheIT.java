package com.example.cinema.cache;

import com.example.cinema.config.JwtTokenService;
import com.example.cinema.modules.identity.business.AuthenticatedUser;
import com.example.cinema.modules.identity.business.User;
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
import com.example.cinema.redis.RedisCircuitBreaker;
import com.example.cinema.redis.TwoLevelCache;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.zip.GZIPInputStream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration tests for T2.1 covering L1/L2 hit-miss metrics, TTL expiry,
 * size eviction, admin cache invalidation, booking/cancel seat synchronization,
 * anti-stampede coalescing, O(1) read query counts, and PostgreSQL fallback when Redis stops.
 */
@Testcontainers
@SpringBootTest(properties = {
        "cinema.cache.l1.enabled=true",
        "cinema.cache.l2.enabled=true",
        "cinema.cache.l1.movie-detail.ttl=1200ms",
        "cinema.cache.l1.movie-detail.maximum-size=2",
        "cinema.cache.l2.movie-detail-ttl=1200ms",
        "cinema.cache.l2.ttl-jitter-ratio=0.0",
        "cinema.cache.l2.circuit-breaker-open-duration=3s",
        "cinema.streams.enabled=false",
        "cinema.cluster.cache-sync-enabled=false",
        "spring.data.redis.timeout=1000ms",
        "spring.data.redis.connect-timeout=1000ms",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
@AutoConfigureObservability
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CacheIT {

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
    private ObjectMapper objectMapper;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private RedisCircuitBreaker circuitBreaker;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SpringDataMovieRepository movieRepository;

    @Autowired
    private AuditoriumJpaRepository auditoriumRepository;

    @Autowired
    private SeatJpaRepository seatRepository;

    @Autowired
    private ShowtimeJpaRepository showtimeRepository;

    @BeforeEach
    void resetState() {
        circuitBreaker.reset();
        clearAllLocalL1Caches();
        if (redis.isRunning()) {
            redisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();
        }
    }

    @Test
    @Order(1)
    void tracksL1AndL2CacheHitMissMetricsAndEnforcesMaximumSize() throws Exception {
        UUID m1 = seedMovie("Cache Metric 1");
        UUID m2 = seedMovie("Cache Metric 2");
        UUID m3 = seedMovie("Cache Metric 3");

        TwoLevelCache detailCache = twoLevelCache(CacheNames.MOVIE_DETAIL);
        Cache<Object, Object> nativeL1 = detailCache.getL1Cache().getNativeCache();
        long hitsBefore = nativeL1.stats().hitCount();
        long missesBefore = nativeL1.stats().missCount();
        Statistics stats = stats();

        // Cold call misses L1 + L2 and loads from PostgreSQL
        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", m1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Cache Metric 1"));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        long missesAfterCold = nativeL1.stats().missCount();
        assertThat(missesAfterCold).isGreaterThan(missesBefore);

        Set<String> redisKeys = redisTemplate.keys("cinema:cache:v1:movie_detail:*");
        assertThat(redisKeys).isNotEmpty();

        // Warm call hits L1 with 0 SQL queries
        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", m1))
                .andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isZero();
        assertThat(nativeL1.stats().hitCount()).isGreaterThan(hitsBefore);

        FunctionCounter hitCounter = meterRegistry.find("cache.gets")
                .tag("cache", CacheNames.MOVIE_DETAIL)
                .tag("result", "hit")
                .functionCounter();
        FunctionCounter missCounter = meterRegistry.find("cache.gets")
                .tag("cache", CacheNames.MOVIE_DETAIL)
                .tag("result", "miss")
                .functionCounter();
        assertThat(hitCounter).isNotNull();
        assertThat(missCounter).isNotNull();
        assertThat(hitCounter.count()).isGreaterThanOrEqualTo(1.0);
        assertThat(missCounter.count()).isGreaterThanOrEqualTo(1.0);

        // Simulate cluster peer with empty local L1 -> must hit Redis L2 with 0 SQL queries
        detailCache.clearLocalL1();
        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", m1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Cache Metric 1"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // Loading m2 and m3 beyond maximum-size=2 triggers Caffeine eviction
        mockMvc.perform(get("/api/v1/movies/{id}", m2)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/movies/{id}", m3)).andExpect(status().isOk());
        nativeL1.cleanUp();
        assertThat(nativeL1.estimatedSize()).isLessThanOrEqualTo(2);
        assertThat(nativeL1.stats().evictionCount()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @Order(2)
    void reloadsFreshDatabaseDataAfterL1AndL2TtlExpires() throws Exception {
        UUID movieId = seedMovie("Title Before TTL");
        Statistics stats = stats();

        // Warm L1 and Redis L2
        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Title Before TTL"));

        // Mutate DB directly to bypass @CacheEvict and observe stale cache before TTL
        jdbcTemplate.update("UPDATE movies SET title = ? WHERE id = ?", "Title After TTL", movieId);

        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Title Before TTL"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // Wait past 1200ms TTL on both L1 and L2 (jitter=0.0)
        Thread.sleep(1500L);

        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Title After TTL"));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
    }

    @Test
    @Order(3)
    void invalidatesCachesOnAdminMutationsAndValidatesPaginationBounds() throws Exception {
        UUID movieId = seedMovie("Evict Movie Before");
        AuditoriumFixture room = seedAuditorium("CacheIT Room A", 2);
        Instant startsAt = LocalDate.of(2032, 6, 15).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(36000);
        UUID showtimeId = seedShowtime(movieId, room.auditoriumId(), startsAt);

        // Warm movie detail, movie list, showtimes schedule, and auditorium page caches
        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Evict Movie Before"));
        mockMvc.perform(get("/api/v1/movies").param("page", "1").param("pageSize", "20"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/showtimes").param("movieId", movieId.toString()).param("date", "2032-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "0").param("size", "20")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());

        // Admin movie PATCH must immediately evict detail and list caches
        mockMvc.perform(patch("/api/v1/admin/movies/{id}", movieId)
                        .with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Evict Movie After\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Evict Movie After"));
        mockMvc.perform(get("/api/v1/movies").param("page", "1").param("pageSize", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].title", hasItem("Evict Movie After")));

        // Admin showtime cancel must immediately evict scheduled showtimes cache
        mockMvc.perform(delete("/api/v1/admin/showtimes/{id}", showtimeId)
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/showtimes").param("movieId", movieId.toString()).param("date", "2032-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", empty()));

        // Admin auditorium create must immediately evict paginated auditoriums cache
        String createdRoomName = "CacheIT Room Created " + UUID.randomUUID();
        MvcResult createdRoomRes = mockMvc.perform(post("/api/v1/admin/auditoriums")
                        .with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", createdRoomName,
                                "seatLayout", List.of(Map.of("row", "A", "from", 1, "to", 2, "type", "STANDARD"))))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID createdRoomId = UUID.fromString(objectMapper.readTree(createdRoomRes.getResponse().getContentAsString())
                .path("id").asText());

        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "0").param("size", "20")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", hasItem(createdRoomName)))
                .andExpect(jsonPath("$.data[0].seats").doesNotExist());

        mockMvc.perform(get("/api/v1/admin/auditoriums/{id}", createdRoomId)
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capacity").value(2))
                .andExpect(jsonPath("$.seats.length()").value(2));

        // Pagination bounds are strictly validated
        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "-1").param("size", "20")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "0").param("size", "51")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    @Order(4)
    void synchronizesSeatAvailabilityCacheOnBookingAndCancellation() throws Exception {
        UUID movieId = seedMovie("Seat Sync Movie");
        AuditoriumFixture room = seedAuditorium("Seat Sync Room", 2);
        Instant startsAt = LocalDate.of(2032, 7, 10).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(43200);
        UUID showtimeId = seedShowtime(movieId, room.auditoriumId(), startsAt);
        String token = seedCustomerToken();
        UUID seatA1 = room.seatIds().get(0);
        UUID seatA2 = room.seatIds().get(1);
        Statistics stats = stats();

        // Warm seat layout (L1) + booked seats set (Redis L2)
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"))
                .andExpect(jsonPath("$[1].status").value("AVAILABLE"));

        // Customer books seatA1 -> BookingCreatedEvent updates Redis booked-seat cache AFTER_COMMIT
        MvcResult createRes = mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "showtimeId", showtimeId,
                                "seatIds", List.of(seatA1)))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID bookingId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("bookingId").asText());

        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(seatA1.toString()))
                .andExpect(jsonPath("$[0].status").value("BOOKED"))
                .andExpect(jsonPath("$[1].id").value(seatA2.toString()))
                .andExpect(jsonPath("$[1].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // Customer cancels booking -> BookingCancelledEvent releases seatA1 in Redis immediately
        mockMvc.perform(delete("/api/v1/bookings/{bookingId}", bookingId)
                        .header("Authorization", token))
                .andExpect(status().isNoContent());

        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"))
                .andExpect(jsonPath("$[1].status").value("AVAILABLE"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // Pre-compressed gzip seat map (>= 512B) stays synchronized after booking with 0 SQL queries
        AuditoriumFixture gzipRoom = seedAuditorium("Seat Gzip Room", 10);
        UUID gzipShowtimeId = seedShowtime(movieId, gzipRoom.auditoriumId(), startsAt.plusSeconds(7200));
        UUID gzipSeat = gzipRoom.seatIds().get(0);

        MvcResult gzipWarm = mockMvc.perform(get("/api/v1/showtimes/{id}/seats", gzipShowtimeId)
                        .header("Accept-Encoding", "gzip"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(gzipWarm.getResponse().getHeader("Content-Encoding")).isEqualTo("gzip");
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gzipWarm.getResponse().getContentAsByteArray()))) {
            JsonNode root = objectMapper.readTree(gis);
            assertThat(root).hasSize(10);
            assertThat(root.get(0).path("status").asText()).isEqualTo("AVAILABLE");
        }

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "showtimeId", gzipShowtimeId,
                                "seatIds", List.of(gzipSeat)))))
                .andExpect(status().isCreated());

        stats.clear();
        MvcResult gzipUpdated = mockMvc.perform(get("/api/v1/showtimes/{id}/seats", gzipShowtimeId)
                        .header("Accept-Encoding", "gzip"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(gzipUpdated.getResponse().getHeader("Content-Encoding")).isEqualTo("gzip");
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gzipUpdated.getResponse().getContentAsByteArray()))) {
            JsonNode root = objectMapper.readTree(gis);
            assertThat(root.get(0).path("id").asText()).isEqualTo(gzipSeat.toString());
            assertThat(root.get(0).path("status").asText()).isEqualTo("BOOKED");
        }
        assertThat(stats.getPrepareStatementCount()).isZero();
    }

    @Test
    @Order(5)
    void preventsCacheStampedeUnderConcurrentColdReads() throws Exception {
        UUID movieId = seedMovie("Stampede Movie");
        AuditoriumFixture room = seedAuditorium("Stampede Room", 2);
        Instant startsAt = LocalDate.of(2032, 8, 5).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(36000);
        UUID showtimeId = seedShowtime(movieId, room.auditoriumId(), startsAt);
        Statistics stats = stats();

        clearAllLocalL1Caches();
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();

        // 20 concurrent cold reads on movie detail must coalesce to 1 DB query
        stats.clear();
        runConcurrently(20, i -> {
            try {
                mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.id").value(movieId.toString()));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(1);

        // 20 concurrent cold reads on showtime schedule must coalesce to 1 DB query
        stats.clear();
        runConcurrently(20, i -> {
            try {
                mockMvc.perform(get("/api/v1/showtimes")
                                .param("movieId", movieId.toString())
                                .param("date", "2032-08-05"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].id").value(showtimeId.toString()));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(1);
    }

    @Test
    @Order(6)
    void guaranteesConstantO1QueryCountAcrossAllReadEndpoints() throws Exception {
        UUID movieId = seedMovie("O1 Query Movie");
        List<AuditoriumFixture> rooms = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            rooms.add(seedAuditorium("O1 Room " + i, 4));
        }
        Instant startsAt = LocalDate.of(2032, 9, 12).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(36000);
        UUID showtimeId = seedShowtime(movieId, rooms.get(0).auditoriumId(), startsAt);

        clearAllLocalL1Caches();
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();
        Statistics stats = stats();

        // 1. Movies list
        stats.clear();
        mockMvc.perform(get("/api/v1/movies").param("page", "1").param("pageSize", "20").param("status", "NOW_SHOWING"))
                .andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(2);
        stats.clear();
        mockMvc.perform(get("/api/v1/movies").param("page", "1").param("pageSize", "20").param("status", "NOW_SHOWING"))
                .andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isZero();

        // 2. Movie detail
        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", movieId)).andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        stats.clear();
        mockMvc.perform(get("/api/v1/movies/{id}", movieId)).andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isZero();

        // 3. Showtimes by movie & UTC date
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes").param("movieId", movieId.toString()).param("date", "2032-09-12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes").param("movieId", movieId.toString()).param("date", "2032-09-12"))
                .andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isZero();

        // 4. Seat availability: <= 3 cold, 0 warm (L1 layout + Redis L2 booked set)
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4));
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(3);
        stats.clear();
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId)).andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isZero();

        // 5. Admin auditoriums page (12+ active rooms, size=10 -> <= 3 queries via IN batch, NOT 1 + 10)
        stats.clear();
        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "0").param("size", "10")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(10))
                .andExpect(jsonPath("$.pagination.totalElements").value(greaterThanOrEqualTo(12)));
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(3);
        stats.clear();
        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "0").param("size", "10")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isZero();
    }

    @Test
    @Order(7)
    void fallsBackGracefullyToPostgreSqlWhenRedisStops() throws Exception {
        UUID movieId = seedMovie("Redis Down Movie");
        AuditoriumFixture room = seedAuditorium("Redis Down Room", 1);
        Instant startsAt = LocalDate.of(2032, 10, 1).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(36000);
        UUID showtimeId = seedShowtime(movieId, room.auditoriumId(), startsAt);

        // Stop real Redis container while L1 is cold so circuit breaker opens on first outage
        redis.stop();
        clearAllLocalL1Caches();
        circuitBreaker.reset();

        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Redis Down Movie"));

        assertThat(circuitBreaker.isAvailable())
                .as("Circuit breaker must trip open when Redis goes down so remaining reads fail-fast to DB")
                .isFalse();

        mockMvc.perform(get("/api/v1/movies").param("page", "1").param("pageSize", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].title", hasItem("Redis Down Movie")));

        mockMvc.perform(get("/api/v1/showtimes").param("movieId", movieId.toString()).param("date", "2032-10-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(showtimeId.toString()));

        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"));

        mockMvc.perform(get("/api/v1/admin/auditoriums").param("page", "0").param("size", "10")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    private UUID seedMovie(String title) {
        Instant now = Instant.now();
        UUID movieId = UUID.randomUUID();
        movieRepository.save(new MovieEntity(
                movieId,
                title,
                "CacheIT fixture",
                120,
                AgeRating.P,
                LocalDate.of(2026, 10, 1),
                null,
                MovieStatus.NOW_SHOWING,
                now,
                now,
                null
        ));
        return movieId;
    }

    private AuditoriumFixture seedAuditorium(String namePrefix, int seatCount) {
        Instant now = Instant.now();
        UUID auditoriumId = UUID.randomUUID();
        auditoriumRepository.save(new AuditoriumEntity(
                auditoriumId,
                namePrefix + "-" + auditoriumId,
                AuditoriumStatus.ACTIVE,
                null,
                now,
                now
        ));
        List<SeatEntity> seats = new ArrayList<>(seatCount);
        for (int i = 1; i <= seatCount; i++) {
            seats.add(new SeatEntity(UUID.randomUUID(), auditoriumId, "A", i, SeatType.STANDARD));
        }
        seatRepository.saveAll(seats);
        List<UUID> seatIds = seats.stream().map(SeatEntity::getId).toList();
        return new AuditoriumFixture(auditoriumId, seatIds);
    }

    private UUID seedShowtime(UUID movieId, UUID auditoriumId, Instant startsAt) {
        Instant now = Instant.now();
        UUID showtimeId = UUID.randomUUID();
        showtimeRepository.save(new ShowtimeEntity(
                showtimeId,
                movieId,
                auditoriumId,
                startsAt,
                startsAt.plusSeconds(8100),
                new BigDecimal("100000.00"),
                ShowtimeStatus.SCHEDULED,
                now,
                now
        ));
        return showtimeId;
    }

    private String seedCustomerToken() {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, username, password_hash, role, created_at, updated_at)
                VALUES (?, ?, 'test-hash', 'CUSTOMER', now(), now())
                """, userId, "cit-" + userId);
        return "Bearer " + jwtTokenService.issue(new AuthenticatedUser(userId, User.Role.CUSTOMER));
    }

    private void clearAllLocalL1Caches() {
        for (String name : cacheManager.getCacheNames()) {
            org.springframework.cache.Cache cache = cacheManager.getCache(name);
            if (cache instanceof TwoLevelCache twoLevelCache) {
                twoLevelCache.clearLocalL1();
            } else if (cache != null) {
                cache.clear();
            }
        }
    }

    private TwoLevelCache twoLevelCache(String name) {
        TwoLevelCache cache = (TwoLevelCache) cacheManager.getCache(name);
        assertThat(cache).isNotNull();
        return cache;
    }

    private Statistics stats() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        return statistics;
    }

    private static void runConcurrently(int threads, IntConsumer action) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    action.accept(index);
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private record AuditoriumFixture(UUID auditoriumId, List<UUID> seatIds) {
    }
}
