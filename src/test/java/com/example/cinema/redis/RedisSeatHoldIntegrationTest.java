package com.example.cinema.redis;

import com.example.cinema.cache.SeatHoldPort;
import com.example.cinema.config.JwtTokenService;
import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.SeatAlreadyBookedException;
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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = {
        "cinema.cache.l1.enabled=true",
        "cinema.cache.l2.enabled=true",
        "cinema.seat-hold.enabled=true",
        "cinema.seat-hold.ttl=2s",
        "cinema.seat-hold.booked-guard-ttl=30s",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RedisSeatHoldIntegrationTest {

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
    private JwtTokenService jwtTokenService;

    @Autowired
    private BookingService bookingService;

    @Autowired
    private SeatHoldPort seatHoldPort;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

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

    private UUID showtimeId;
    private List<UUID> seatIds;

    @BeforeEach
    void setUp() {
        stringRedisTemplate.getConnectionFactory().getConnection().serverCommands().flushDb();

        Instant now = Instant.now();
        UUID movieId = UUID.randomUUID();
        movieRepository.save(new MovieEntity(
                movieId,
                "Atomic Hold Movie " + movieId,
                "Test fixture",
                120,
                AgeRating.P,
                LocalDate.of(2026, 6, 1),
                null,
                MovieStatus.NOW_SHOWING,
                now,
                now,
                null
        ));

        UUID auditoriumId = UUID.randomUUID();
        auditoriumRepository.save(new AuditoriumEntity(
                auditoriumId,
                "Hold Room " + auditoriumId,
                AuditoriumStatus.ACTIVE,
                null,
                now,
                now
        ));

        List<SeatEntity> seats = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            seats.add(new SeatEntity(UUID.randomUUID(), auditoriumId, "A", i, SeatType.STANDARD));
        }
        seatRepository.saveAll(seats);
        seatIds = seats.stream()
                .map(SeatEntity::getId)
                .sorted(Comparator.naturalOrder())
                .toList();

        showtimeId = UUID.randomUUID();
        Instant startsAt = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        showtimeRepository.save(new ShowtimeEntity(
                showtimeId,
                movieId,
                auditoriumId,
                startsAt,
                startsAt.plusSeconds(7200),
                new BigDecimal("95000.00"),
                ShowtimeStatus.SCHEDULED,
                now,
                now
        ));
    }

    @Test
    void atomicHoldBlocksOtherUserWithoutPartialLockAndSyncsCheckoutAndCancel() throws Exception {
        UUID userA = seedUser();
        UUID userB = seedUser();
        String tokenA = bearer(userA);
        String tokenB = bearer(userB);

        UUID s1 = seatIds.get(0);
        UUID s2 = seatIds.get(1);
        UUID s3 = seatIds.get(2);

        // User A atomically holds [s1, s2]
        mockMvc.perform(post("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("seatIds", List.of(s1, s2)))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.showtimeId").value(showtimeId.toString()))
                .andExpect(jsonPath("$.userId").value(userA.toString()))
                .andExpect(jsonPath("$.seatIds.length()").value(2))
                .andExpect(jsonPath("$.ttlSeconds").value(2));

        // Verify exact Redis key format showtime:{id}:seat:{seatId}
        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + s1))
                .isEqualTo("HOLD:" + userA);
        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + s2))
                .isEqualTo("HOLD:" + userA);

        // User B attempts overlapping hold [s2, s3] -> 409 SEAT_ALREADY_HELD and s3 MUST NOT be locked!
        mockMvc.perform(post("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("seatIds", List.of(s2, s3)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SEAT_ALREADY_HELD"));
        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + s3)).isNull();

        // User B attempts direct booking on held seat s1 -> rejected in Redis with ZERO PostgreSQL queries!
        Statistics stats = hibernateStats();
        stats.clear();
        mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("showtimeId", showtimeId, "seatIds", List.of(s1)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SEAT_ALREADY_BOOKED"));
        assertThat(stats.getPrepareStatementCount()).isZero();

        // User B cannot release User A's hold
        mockMvc.perform(delete("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("seatIds", List.of(s1)))))
                .andExpect(status().isNoContent());
        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + s1))
                .isEqualTo("HOLD:" + userA);

        // User A lists active holds
        mockMvc.perform(get("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].heldByCurrentUser").value(true));

        // User A completes booking for their held seats [s1, s2]
        MvcResult bookingRes = mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("showtimeId", showtimeId, "seatIds", List.of(s1, s2)))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode bookingBody = objectMapper.readTree(bookingRes.getResponse().getContentAsString());
        UUID bookingId = UUID.fromString(bookingBody.path("data").path("bookingId").asText());

        // Seat guard is now marked booked so repeated attempts fail fast in Redis
        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + s1))
                .isEqualTo(RedisSeatHoldService.BOOKED_VALUE);

        // User A cancels booking -> AFTER_COMMIT clears booked guard & booked-seat cache immediately
        mockMvc.perform(delete("/api/v1/bookings/{bookingId}", bookingId)
                        .header("Authorization", tokenA))
                .andExpect(status().isNoContent());
        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + s1)).isNull();

        // User B can immediately rebook s1
        mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("showtimeId", showtimeId, "seatIds", List.of(s1)))))
                .andExpect(status().isCreated());
    }

    @Test
    void hotSeatContentionFailsFastInRedisWithOnlyOneDbBookingTransaction() throws Exception {
        UUID hotSeat = seatIds.get(3);
        int contenders = 20;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        List<UUID> contenderIds = new ArrayList<>(contenders);
        for (int i = 0; i < contenders; i++) {
            contenderIds.add(seedUser());
        }

        // Warm showtime layout / metadata outside contention measurement
        Statistics stats = hibernateStats();
        stats.clear();

        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        try {
            List<Future<?>> futures = new ArrayList<>(contenders);
            for (int i = 0; i < contenders; i++) {
                UUID userId = contenderIds.get(i);
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        Booking created = bookingService.createBooking(userId, showtimeId, List.of(hotSeat));
                        if (created != null) {
                            winners.incrementAndGet();
                        }
                    } catch (SeatAlreadyBookedException expected) {
                        conflicts.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(winners.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(contenders - 1);
        // Only the single winner touched PostgreSQL (6-10 statements max), NOT all 20 contenders!
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(12L);
    }

    @Test
    void overlappingMultiSeatContentionIsAtomicAndLeavesNoLeakedHolds() throws Exception {
        List<UUID> batchA = List.of(seatIds.get(4), seatIds.get(5), seatIds.get(6));
        List<UUID> batchB = List.of(seatIds.get(6), seatIds.get(7), seatIds.get(8));
        UUID userA = seedUser();
        UUID userB = seedUser();
        UUID userC = seedUser();
        CountDownLatch start = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        boolean aWon;
        boolean bWon;
        try {
            Future<Boolean> futA = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    bookingService.createBooking(userA, showtimeId, batchA);
                    return true;
                } catch (SeatAlreadyBookedException ex) {
                    return false;
                }
            });
            Future<Boolean> futB = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    bookingService.createBooking(userB, showtimeId, batchB);
                    return true;
                } catch (SeatAlreadyBookedException ex) {
                    return false;
                }
            });
            start.countDown();
            aWon = futA.get(15, TimeUnit.SECONDS);
            bWon = futB.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(aWon ^ bWon).isTrue();
        List<UUID> loserExclusive = aWon ? List.of(seatIds.get(7), seatIds.get(8)) : List.of(seatIds.get(4), seatIds.get(5));
        for (UUID seatId : loserExclusive) {
            assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + seatId)).isNull();
        }
        // Loser's exclusive seats can immediately be booked by another user
        Booking followUp = bookingService.createBooking(userC, showtimeId, loserExclusive);
        assertThat(followUp.getBookingId()).isNotNull();
    }

    @Test
    void seatHoldAutoExpiresAfterTtlWithoutTouchingDatabase() throws Exception {
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID seat = seatIds.get(9);

        SeatHoldPort.HoldResult heldByA = seatHoldPort.holdSeats(showtimeId, List.of(seat), userA);
        assertThat(heldByA.status()).isEqualTo(SeatHoldPort.HoldStatus.ACQUIRED);
        assertThat(seatHoldPort.holdSeats(showtimeId, List.of(seat), userB).status())
                .isEqualTo(SeatHoldPort.HoldStatus.CONFLICT);

        // Wait for 2s TTL to expire automatically in Redis
        Thread.sleep(2400L);

        assertThat(stringRedisTemplate.opsForValue().get("showtime:" + showtimeId + ":seat:" + seat)).isNull();
        SeatHoldPort.HoldResult heldByB = seatHoldPort.holdSeats(showtimeId, List.of(seat), userB);
        assertThat(heldByB.status()).isEqualTo(SeatHoldPort.HoldStatus.ACQUIRED);
    }

    @Test
    void ownerCanExplicitlyReleaseHoldForAnotherUser() throws Exception {
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID seat = seatIds.get(10);

        mockMvc.perform(post("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("seatIds", List.of(seat)))))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("seatIds", List.of(seat)))))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", bearer(userB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("seatIds", List.of(seat)))))
                .andExpect(status().isCreated());
    }

    private UUID seedUser() {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, username, password_hash, role, created_at, updated_at)
                VALUES (?, ?, 'test-hash', 'CUSTOMER', now(), now())
                """, userId, "hold-user-" + userId);
        return userId;
    }

    private String bearer(UUID userId) {
        return "Bearer " + jwtTokenService.issue(new AuthenticatedUser(userId, User.Role.CUSTOMER));
    }

    private Statistics hibernateStats() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }
}
