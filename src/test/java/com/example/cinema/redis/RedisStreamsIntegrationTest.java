package com.example.cinema.redis;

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
import com.example.cinema.redis.stream.BookingBackgroundTaskProcessor;
import com.example.cinema.redis.stream.RedisStreamProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.connection.stream.MapRecord;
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
        "cinema.streams.enabled=true",
        "cinema.streams.poll-interval=50ms",
        "cinema.streams.poll-batch-size=20",
        "cinema.cache.l2.circuit-breaker-open-duration=1s",
        "spring.data.redis.timeout=1000ms",
        "spring.data.redis.connect-timeout=1000ms"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RedisStreamsIntegrationTest {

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
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private BookingBackgroundTaskProcessor backgroundProcessor;

    @Autowired
    private RedisStreamProperties streamProperties;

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
        Instant now = Instant.now();
        UUID movieId = UUID.randomUUID();
        movieRepository.save(new MovieEntity(
                movieId,
                "Streams Movie " + movieId,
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
                "Streams Room " + auditoriumId,
                AuditoriumStatus.ACTIVE,
                null,
                now,
                now
        ));

        List<SeatEntity> seats = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            seats.add(new SeatEntity(UUID.randomUUID(), auditoriumId, "B", i, SeatType.STANDARD));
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
                new BigDecimal("100000.00"),
                ShowtimeStatus.SCHEDULED,
                now,
                now
        ));
    }

    @Test
    void bookingAndCancellationTriggerAsyncBackgroundTasksViaRedisStream() throws Exception {
        UUID userId = seedUser();
        String token = bearer(userId);
        List<UUID> picked = List.of(seatIds.get(0), seatIds.get(1));

        MvcResult createRes = mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("showtimeId", showtimeId, "seatIds", picked))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID bookingId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("bookingId").asText());

        // Consumer processes BOOKING_CREATED asynchronously (+20 points for 2 seats)
        awaitCondition(() -> backgroundProcessor.getLoyaltyPointsForBooking(bookingId) == 20L, 5000L);
        assertThat(backgroundProcessor.getRecentRecords())
                .anyMatch(r -> bookingId.equals(r.bookingId())
                        && "BOOKING_CREATED".equals(r.eventType())
                        && "CONFIRMATION_EMAIL_SENT".equals(r.notificationAction()));

        // Cancel booking -> BOOKING_CANCELLED processed asynchronously (loyalty points back to 0)
        mockMvc.perform(delete("/api/v1/bookings/{bookingId}", bookingId)
                        .header("Authorization", token))
                .andExpect(status().isNoContent());

        awaitCondition(() -> backgroundProcessor.getLoyaltyPointsForBooking(bookingId) == 0L, 5000L);
        assertThat(backgroundProcessor.getRecentRecords())
                .anyMatch(r -> bookingId.equals(r.bookingId())
                        && "BOOKING_CANCELLED".equals(r.eventType())
                        && "CANCELLATION_EMAIL_SENT".equals(r.notificationAction()));
    }

    @Test
    void asyncSpikeIntakeQueuesBurstProcessesAllAndIsolatesUserStatus() throws Exception {
        UUID userA = seedUser();
        UUID userB = seedUser();
        String tokenA = bearer(userA);
        String tokenB = bearer(userB);

        // Enqueue 5 distinct seat bookings + 1 conflicting booking for seatIds.get(2)
        List<UUID> distinctRequestIds = new ArrayList<>();
        for (int i = 2; i <= 6; i++) {
            MvcResult res = mockMvc.perform(post("/api/v1/bookings/async")
                            .header("Authorization", tokenA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "showtimeId", showtimeId,
                                    "seatIds", List.of(seatIds.get(i))))))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.status").value("QUEUED"))
                    .andReturn();
            UUID reqId = UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString())
                    .path("requestId").asText());
            distinctRequestIds.add(reqId);
        }

        // Wait until all 5 distinct async bookings complete
        for (UUID reqId : distinctRequestIds) {
            awaitCondition(() -> fetchTicketState(reqId, tokenA).equals("COMPLETED"), 5000L);
            mockMvc.perform(get("/api/v1/bookings/async/{requestId}", reqId)
                            .header("Authorization", tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.bookingId").isNotEmpty())
                    .andExpect(jsonPath("$.bookingCode").isNotEmpty());
        }

        // User B cannot view User A's async booking ticket
        mockMvc.perform(get("/api/v1/bookings/async/{requestId}", distinctRequestIds.get(0))
                        .header("Authorization", tokenB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ASYNC_BOOKING_NOT_FOUND"));

        // User B queues a booking for an already-booked seat -> worker records FAILED (SEAT_ALREADY_BOOKED)
        MvcResult conflictEnqueue = mockMvc.perform(post("/api/v1/bookings/async")
                        .header("Authorization", tokenB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "showtimeId", showtimeId,
                                "seatIds", List.of(seatIds.get(2))))))
                .andExpect(status().isAccepted())
                .andReturn();
        UUID conflictReqId = UUID.fromString(objectMapper.readTree(conflictEnqueue.getResponse().getContentAsString())
                .path("requestId").asText());

        awaitCondition(() -> fetchTicketState(conflictReqId, tokenB).equals("FAILED"), 5000L);
        mockMvc.perform(get("/api/v1/bookings/async/{requestId}", conflictReqId)
                        .header("Authorization", tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("SEAT_ALREADY_BOOKED"));
    }

    @Test
    void malformedStreamMessageIsRoutedToDeadLetterStream() throws Exception {
        long dlqBefore = streamLength(streamProperties.getDlqStreamKey());

        stringRedisTemplate.opsForStream().add(MapRecord.create(
                streamProperties.getRequestsStreamKey(),
                Map.of("requestId", "not-a-uuid", "userId", "bad", "showtimeId", "bad", "seatIds", "bad")
        ));

        awaitCondition(() -> streamLength(streamProperties.getDlqStreamKey()) > dlqBefore, 5000L);
        assertThat(streamLength(streamProperties.getDlqStreamKey())).isGreaterThan(dlqBefore);
    }

    private long streamLength(String streamKey) {
        Long size = stringRedisTemplate.opsForStream().size(streamKey);
        return size != null ? size : 0L;
    }

    private String fetchTicketState(UUID requestId, String token) {
        try {
            MvcResult res = mockMvc.perform(get("/api/v1/bookings/async/{requestId}", requestId)
                            .header("Authorization", token))
                    .andReturn();
            if (res.getResponse().getStatus() != 200) {
                return "";
            }
            JsonNode node = objectMapper.readTree(res.getResponse().getContentAsString());
            return node.path("status").asText("");
        } catch (Exception ex) {
            return "";
        }
    }

    private static void awaitCondition(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50L);
        }
        assertThat(condition.getAsBoolean()).as("Condition did not become true within %dms", timeoutMs).isTrue();
    }

    private UUID seedUser() {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, username, password_hash, role, created_at, updated_at)
                VALUES (?, ?, 'test-hash', 'CUSTOMER', now(), now())
                """, userId, "stm-" + userId);
        return userId;
    }

    private String bearer(UUID userId) {
        return "Bearer " + jwtTokenService.issue(new AuthenticatedUser(userId, User.Role.CUSTOMER));
    }
}
