package com.example.cinema.integration;

import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.IdempotencyConflictException;
import com.example.cinema.modules.booking.business.SeatAlreadyBookedException;
import com.example.cinema.modules.booking.business.bookingSeat;
import com.example.cinema.modules.theater.business.Auditorium;
import com.example.cinema.modules.theater.business.AuditoriumService;
import com.example.cinema.modules.theater.business.CreateAuditoriumCommand;
import com.example.cinema.modules.theater.business.CreateShowtimeCommand;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.Showtime;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi;
import com.example.cinema.modules.theater.business.ShowtimeService;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class BookingConcurrencyIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private AuditoriumService auditoriums;

    @Autowired
    private ShowtimeService showtimes;

    @Autowired
    private ShowtimeModuleApi showtimeModuleApi;

    @Autowired
    private BookingService bookings;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID movieId;
    private Auditorium room;
    private Showtime showtime;
    private List<Seat> seats;

    @BeforeEach
    void seed() {
        movieId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO movies (id, title, description, duration_minutes, age_rating, release_date, status, created_at, updated_at)
                VALUES (?, 'Booking Concurrency Movie', 'Test fixture', 120, 'P', CURRENT_DATE, 'NOW_SHOWING', now(), now())
                """, movieId);
        room = auditoriums.create(new CreateAuditoriumCommand(
                "Booking Room " + UUID.randomUUID(),
                List.of(new CreateAuditoriumCommand.SeatDefinition("A", 1, 10, SeatType.STANDARD))
        ));
        seats = auditoriums.findSeats(room.id()).stream()
                .sorted(Comparator.comparing(Seat::id))
                .toList();
        Instant startsAt = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        showtime = showtimes.create(new CreateShowtimeCommand(
                movieId,
                room.id(),
                startsAt,
                new BigDecimal("90000.00")
        ));
    }

    @Test
    void sharedShowtimeLockAllowsConcurrentTransactionsWithoutBlockingEachOther() throws Exception {
        var bothAcquired = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<UUID> first = executor.submit(() -> transactionTemplate.execute(status -> {
                var metadata = showtimeModuleApi.lockShowtimeMetadataForBooking(showtime.id());
                awaitBarrier(bothAcquired);
                return metadata.showtimeId();
            }));
            Future<UUID> second = executor.submit(() -> transactionTemplate.execute(status -> {
                var metadata = showtimeModuleApi.lockShowtimeMetadataForBooking(showtime.id());
                awaitBarrier(bothAcquired);
                return metadata.showtimeId();
            }));

            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(showtime.id());
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(showtime.id());
        }
    }

    @Test
    void concurrentBookingsForDifferentSeatsOnSameShowtimeAllSucceed() throws Exception {
        int threads = seats.size();
        var startGate = new CyclicBarrier(threads);
        List<UUID> userIds = createUsers(threads);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Booking>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                UUID userId = userIds.get(i);
                UUID seatId = seats.get(i).id();
                futures.add(executor.submit(() -> {
                    awaitBarrier(startGate);
                    return bookings.createBooking(userId, showtime.id(), List.of(seatId));
                }));
            }

            for (Future<Booking> future : futures) {
                Booking created = future.get(20, TimeUnit.SECONDS);
                assertThat(created.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
                assertThat(created.getBookingCode()).startsWith("BK-");
            }
        }

        Integer persistedBookings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                Integer.class,
                showtime.id()
        );
        assertThat(persistedBookings).isEqualTo(threads);
    }

    @Test
    void concurrentOppositeOrderOverlappingBookingsHaveOneWinnerAndZeroDeadlocks() throws Exception {
        UUID seatLow = seats.get(0).id();
        UUID seatHigh = seats.get(1).id();
        List<UUID> userIds = createUsers(2);
        var startGate = new CyclicBarrier(2);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<String> first = executor.submit(() -> {
                awaitBarrier(startGate);
                try {
                    Booking booking = bookings.createBooking(userIds.get(0), showtime.id(), List.of(seatHigh, seatLow));
                    assertThat(booking.getSeats()).extracting(bookingSeat::getSeatId).containsExactly(seatLow, seatHigh);
                    return "OK";
                } catch (RuntimeException ex) {
                    return ex.getClass().getSimpleName();
                }
            });
            Future<String> second = executor.submit(() -> {
                awaitBarrier(startGate);
                try {
                    Booking booking = bookings.createBooking(userIds.get(1), showtime.id(), List.of(seatLow, seatHigh));
                    assertThat(booking.getSeats()).extracting(bookingSeat::getSeatId).containsExactly(seatLow, seatHigh);
                    return "OK";
                } catch (RuntimeException ex) {
                    return ex.getClass().getSimpleName();
                }
            });

            List<String> outcomes = List.of(
                    first.get(20, TimeUnit.SECONDS),
                    second.get(20, TimeUnit.SECONDS)
            );
            assertThat(outcomes).containsExactlyInAnyOrder("OK", "SeatAlreadyBookedException");
        }

        Integer activeSeatRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM booking_seats WHERE showtime_id = ? AND released_at IS NULL",
                Integer.class,
                showtime.id()
        );
        assertThat(activeSeatRows).isEqualTo(2);
    }

    @Test
    void multiSeatBookingRollsBackAtomicallyWhenOneSeatIsAlreadyBooked() {
        List<UUID> userIds = createUsers(2);
        UUID seat1 = seats.get(0).id();
        UUID seat2 = seats.get(1).id();
        UUID seat3 = seats.get(2).id();

        bookings.createBooking(userIds.get(0), showtime.id(), List.of(seat2));

        assertThatThrownBy(() -> bookings.createBooking(userIds.get(1), showtime.id(), List.of(seat1, seat2, seat3)))
                .isInstanceOf(SeatAlreadyBookedException.class);

        Integer activeSeatRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM booking_seats WHERE showtime_id = ? AND released_at IS NULL",
                Integer.class,
                showtime.id()
        );
        assertThat(activeSeatRows).isEqualTo(1);
        assertThat(bookings.getSeatAvailability(showtime.id()).stream()
                .filter(seat -> seat.booked())
                .map(seat -> seat.seat().seatId()))
                .containsExactly(seat2);
    }

    @Test
    void concurrentIdempotencyStormCreatesSingleBookingAndRejectsPayloadMismatch() throws Exception {
        int stormSize = 12;
        UUID userId = createUsers(1).get(0);
        UUID seat1 = seats.get(0).id();
        UUID seat2 = seats.get(1).id();
        String idempotencyKey = "idem-storm-" + UUID.randomUUID();
        var startGate = new CyclicBarrier(stormSize);

        Set<UUID> returnedIds = new HashSet<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Booking>> futures = new ArrayList<>();
            for (int i = 0; i < stormSize; i++) {
                futures.add(executor.submit(() -> {
                    awaitBarrier(startGate);
                    return bookings.createBooking(userId, showtime.id(), List.of(seat1), idempotencyKey);
                }));
            }
            for (Future<Booking> future : futures) {
                returnedIds.add(future.get(20, TimeUnit.SECONDS).getBookingId());
            }
        }

        assertThat(returnedIds).hasSize(1);
        UUID bookingId = returnedIds.iterator().next();

        Booking retry = bookings.createBooking(userId, showtime.id(), List.of(seat1), idempotencyKey);
        assertThat(retry.getBookingId()).isEqualTo(bookingId);

        Integer bookingRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = ? AND user_id = ?",
                Integer.class,
                showtime.id(),
                userId
        );
        assertThat(bookingRows).isEqualTo(1);

        UUID recordedBookingId = jdbc.queryForObject(
                "SELECT booking_id FROM booking_idempotency_keys WHERE user_id = ? AND idempotency_key = ?",
                UUID.class,
                userId,
                idempotencyKey
        );
        assertThat(recordedBookingId).isEqualTo(bookingId);

        assertThatThrownBy(() -> bookings.createBooking(userId, showtime.id(), List.of(seat2), idempotencyKey))
                .isInstanceOf(IdempotencyConflictException.class);

        // Expire the key in PostgreSQL and verify atomic ON CONFLICT DO UPDATE renewal
        jdbc.update(
                "UPDATE booking_idempotency_keys SET expires_at = now() - interval '1 second' WHERE user_id = ? AND idempotency_key = ?",
                userId,
                idempotencyKey
        );
        Booking renewed = bookings.createBooking(userId, showtime.id(), List.of(seat2), idempotencyKey);
        assertThat(renewed.getBookingId()).isNotEqualTo(bookingId);
    }

    private List<UUID> createUsers(int count) {
        List<UUID> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            UUID userId = UUID.randomUUID();
            jdbc.update(
                    "INSERT INTO users (id, username, password_hash, role, created_at, updated_at) VALUES (?, ?, 'test', 'CUSTOMER', now(), now())",
                    userId,
                    "booking-user-" + userId
            );
            ids.add(userId);
        }
        return ids;
    }

    private static void awaitBarrier(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception ex) {
            throw new IllegalStateException("Barrier failed", ex);
        }
    }
}
