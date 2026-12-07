package com.example.cinema.integration;

import com.example.cinema.config.JwtTokenService;
import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingPage;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.event.BookingCancelledEvent;
import com.example.cinema.modules.booking.business.event.BookingCreatedEvent;
import com.example.cinema.modules.identity.business.AuthenticatedUser;
import com.example.cinema.modules.identity.business.User;
import com.example.cinema.modules.theater.business.Auditorium;
import com.example.cinema.modules.theater.business.AuditoriumService;
import com.example.cinema.modules.theater.business.CreateAuditoriumCommand;
import com.example.cinema.modules.theater.business.CreateShowtimeCommand;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.Showtime;
import com.example.cinema.modules.theater.business.ShowtimeService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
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
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(BookingQueryCountAndApiIntegrationTest.EventCaptureConfig.class)
class BookingQueryCountAndApiIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private AuditoriumService auditoriums;

    @Autowired
    private ShowtimeService showtimes;

    @Autowired
    private BookingService bookings;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private CapturedBookingEvents capturedEvents;

    private Showtime showtime;
    private List<Seat> seats;
    private Statistics statistics;

    @BeforeEach
    void setUp() {
        capturedEvents.clear();
        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);

        UUID movieId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO movies (id, title, description, duration_minutes, age_rating, release_date, status, created_at, updated_at)
                VALUES (?, 'Query Count Movie', 'Test fixture', 120, 'P', CURRENT_DATE, 'NOW_SHOWING', now(), now())
                """, movieId);
        Auditorium room = auditoriums.create(new CreateAuditoriumCommand(
                "Query Room " + UUID.randomUUID(),
                List.of(
                        new CreateAuditoriumCommand.SeatDefinition("A", 1, 15, SeatType.STANDARD),
                        new CreateAuditoriumCommand.SeatDefinition("B", 1, 15, SeatType.VIP)
                )
        ));
        seats = auditoriums.findSeats(room.id()).stream()
                .sorted(Comparator.comparing(Seat::id))
                .toList();
        Instant startsAt = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        showtime = showtimes.create(new CreateShowtimeCommand(
                movieId,
                room.id(),
                startsAt,
                new BigDecimal("100000.00")
        ));
    }

    @Test
    void userHistoryListExecutesAtMostTwoQueriesRegardlessOfBookingCount() {
        UUID userId = createUser(User.Role.CUSTOMER);
        for (int i = 0; i < 25; i++) {
            bookings.createBooking(userId, showtime.id(), List.of(seats.get(i).id()));
        }

        statistics.clear();
        BookingPage page = bookings.getBookingSummariesByUserId(userId, 1, 10);

        assertThat(page.items()).hasSize(10);
        assertThat(page.totalItems()).isEqualTo(25);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(2L);
    }

    @Test
    void adminFilteredListUsesConstantQueryCountAndSkipsCountOnSinglePage() {
        UUID userId = createUser(User.Role.CUSTOMER);
        Booking first = bookings.createBooking(userId, showtime.id(), List.of(seats.get(0).id()));
        bookings.createBooking(userId, showtime.id(), List.of(seats.get(1).id()));
        bookings.cancelBooking(userId, first.getBookingId());

        statistics.clear();
        BookingPage page = bookings.getAdminBookingSummaries(BookingStatus.CANCELLED, userId, showtime.id(), 1, 20);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).bookingId()).isEqualTo(first.getBookingId());
        assertThat(page.totalItems()).isEqualTo(1);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1L);
    }

    @Test
    void httpEndpointsReturnEnvelopesEnforceOwnerAdminAndPublishAfterCommitEvents() throws Exception {
        UUID ownerId = createUser(User.Role.CUSTOMER);
        UUID otherCustomerId = createUser(User.Role.CUSTOMER);
        UUID adminId = createUser(User.Role.ADMIN);

        String ownerToken = jwtTokenService.issue(new AuthenticatedUser(ownerId, User.Role.CUSTOMER));
        String otherToken = jwtTokenService.issue(new AuthenticatedUser(otherCustomerId, User.Role.CUSTOMER));
        String adminToken = jwtTokenService.issue(new AuthenticatedUser(adminId, User.Role.ADMIN));
        UUID targetSeatId = seats.get(0).id();

        String createBody = mockMvc.perform(post("/api/v1/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"showtimeId":"%s","seatIds":["%s"]}
                                """.formatted(showtime.id(), targetSeatId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andExpect(jsonPath("$.data.bookingId").isNotEmpty())
                .andExpect(jsonPath("$.data.bookingCode").isNotEmpty())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode createdJson = objectMapper.readTree(createBody).get("data");
        String bookingId = createdJson.get("bookingId").asText();
        assertThat(createdJson.get("id").asText()).isEqualTo(bookingId);
        assertThat(capturedEvents.createdEvents).hasSize(1);
        assertThat(capturedEvents.createdEvents.get(0).bookingId().toString()).isEqualTo(bookingId);

        mockMvc.perform(get("/api/v1/bookings/me")
                        .param("page", "1")
                        .param("pageSize", "10")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].bookingId").value(bookingId))
                .andExpect(jsonPath("$.data[0].bookingCode").value(createdJson.get("bookingCode").asText()))
                .andExpect(jsonPath("$.data[0].seats").doesNotExist())
                .andExpect(jsonPath("$.pagination.totalElements").value(1))
                .andExpect(jsonPath("$.meta.totalItems").value(1));

        mockMvc.perform(get("/api/v1/bookings/{id}", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOOKING_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/bookings/{id}", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookingId").value(bookingId));

        mockMvc.perform(get("/api/v1/admin/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("status", "CONFIRMED")
                        .param("showtimeId", showtime.id().toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].bookingId").value(bookingId))
                .andExpect(jsonPath("$.pagination.totalElements").value(1));

        mockMvc.perform(delete("/api/v1/bookings/{id}", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        assertThat(capturedEvents.cancelledEvents).hasSize(1);
        assertThat(capturedEvents.cancelledEvents.get(0).releasedSeatIds()).containsExactly(targetSeatId);

        mockMvc.perform(delete("/api/v1/bookings/{id}", bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("BOOKING_CANNOT_BE_CANCELLED"));

        mockMvc.perform(post("/api/v1/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"showtimeId":"%s","seatIds":["%s"]}
                                """.formatted(showtime.id(), targetSeatId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));
    }

    @Test
    void idempotencyHeaderReplaysSameBookingAndReturns409OnPayloadMismatch() throws Exception {
        UUID customerId = createUser(User.Role.CUSTOMER);
        String token = jwtTokenService.issue(new AuthenticatedUser(customerId, User.Role.CUSTOMER));
        UUID seat1 = seats.get(0).id();
        UUID seat2 = seats.get(1).id();
        String key = "idem-http-" + UUID.randomUUID();
        String firstBody = """
                {"showtimeId":"%s","seatIds":["%s"]}
                """.formatted(showtime.id(), seat1);

        String createdResponse = mockMvc.perform(post("/api/v1/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstBody))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String bookingId = objectMapper.readTree(createdResponse).get("data").get("bookingId").asText();

        mockMvc.perform(post("/api/v1/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(firstBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.bookingId").value(bookingId));

        mockMvc.perform(post("/api/v1/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"showtimeId":"%s","seatIds":["%s"]}
                                """.formatted(showtime.id(), seat2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
    }

    private UUID createUser(User.Role role) {
        UUID userId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO users (id, username, password_hash, role, created_at, updated_at) VALUES (?, ?, 'test', ?, now(), now())",
                userId,
                "b6-user-" + userId,
                role.name()
        );
        return userId;
    }

    @TestConfiguration
    static class EventCaptureConfig {
        @Bean
        CapturedBookingEvents capturedBookingEvents() {
            return new CapturedBookingEvents();
        }
    }

    static class CapturedBookingEvents {
        final List<BookingCreatedEvent> createdEvents = new CopyOnWriteArrayList<>();
        final List<BookingCancelledEvent> cancelledEvents = new CopyOnWriteArrayList<>();

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        void onCreated(BookingCreatedEvent event) {
            createdEvents.add(event);
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        void onCancelled(BookingCancelledEvent event) {
            cancelledEvents.add(event);
        }

        void clear() {
            createdEvents.clear();
            cancelledEvents.clear();
        }
    }
}
