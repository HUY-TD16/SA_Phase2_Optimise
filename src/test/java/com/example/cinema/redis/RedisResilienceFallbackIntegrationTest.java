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
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = {
        "cinema.cache.l1.enabled=false",
        "cinema.cache.l2.enabled=true",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1",
        "spring.data.redis.timeout=150ms",
        "spring.data.redis.connect-timeout=150ms",
        "cinema.cache.l2.circuit-breaker-open-duration=10s"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RedisResilienceFallbackIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RedisCircuitBreaker circuitBreaker;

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

    @Test
    void allReadEndpointsFallbackGracefullyToPostgreSqlWhenRedisIsUnavailable() throws Exception {
        Instant now = Instant.parse("2030-11-20T10:00:00Z");
        UUID movieId = UUID.randomUUID();
        UUID roomId = UUID.randomUUID();
        UUID seatId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        Instant startsAt = LocalDate.of(2030, 11, 22).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(3600);

        movieRepository.save(new MovieEntity(movieId, "Resilience Movie", "Desc", 120, AgeRating.P,
                LocalDate.of(2030, 11, 1), null, MovieStatus.NOW_SHOWING, now, now, null));
        auditoriumRepository.save(new AuditoriumEntity(roomId, "Resilience Room " + roomId,
                AuditoriumStatus.ACTIVE, null, now, now));
        seatRepository.save(new SeatEntity(seatId, roomId, "A", 1, SeatType.STANDARD));
        showtimeRepository.save(new ShowtimeEntity(showtimeId, movieId, roomId, startsAt, startsAt.plusSeconds(8100),
                new BigDecimal("95000.00"), ShowtimeStatus.SCHEDULED, now, now));

        mockMvc.perform(get("/api/v1/movies/{id}", movieId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Resilience Movie"));

        assertThat(circuitBreaker.isAvailable())
                .as("Circuit breaker must open after first Redis outage so subsequent calls fail-fast to DB")
                .isFalse();

        mockMvc.perform(get("/api/v1/movies").param("page", "1").param("pageSize", "20"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/showtimes")
                        .param("movieId", movieId.toString())
                        .param("date", "2030-11-22"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(showtimeId.toString()));

        mockMvc.perform(get("/api/v1/showtimes/{id}/seats", showtimeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"));

        mockMvc.perform(get("/api/v1/admin/auditoriums").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        UUID customerId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, username, password_hash, role, created_at, updated_at)
                VALUES (?, ?, 'test-hash', 'CUSTOMER', now(), now())
                """, customerId, "res-" + customerId);
        String customerToken = "Bearer " + jwtTokenService.issue(
                new AuthenticatedUser(customerId, User.Role.CUSTOMER));

        // Explicit seat hold reports 503 when Redis is down
        mockMvc.perform(post("/api/v1/showtimes/{id}/seats/holds", showtimeId)
                        .header("Authorization", customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seatIds\":[\"" + seatId + "\"]}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("SEAT_HOLD_UNAVAILABLE"));

        // Direct booking fails open to PostgreSQL and enforces DB unique constraint
        mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"showtimeId\":\"" + showtimeId + "\",\"seatIds\":[\"" + seatId + "\"]}"))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"showtimeId\":\"" + showtimeId + "\",\"seatIds\":[\"" + seatId + "\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SEAT_ALREADY_BOOKED"));

        // Async queue reports 503 cleanly when Redis is unavailable
        mockMvc.perform(post("/api/v1/bookings/async")
                        .header("Authorization", customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"showtimeId\":\"" + showtimeId + "\",\"seatIds\":[\"" + seatId + "\"]}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("BOOKING_QUEUE_UNAVAILABLE"));
    }
}
