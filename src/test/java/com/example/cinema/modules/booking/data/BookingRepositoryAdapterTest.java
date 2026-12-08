package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingPage;
import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import com.example.cinema.modules.booking.business.PaymentStatus;
import com.example.cinema.modules.booking.business.SeatAlreadyBookedException;
import com.example.cinema.modules.booking.business.bookingSeat;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BookingRepositoryAdapterTest {

    @Test
    void translatesActiveSeatConstraintViolationOnFlushToSeatAlreadyBookedException() {
        BookingJpaRepository bookingJpaRepository = mock(BookingJpaRepository.class);
        BookingSeatJpaRepository bookingSeatJpaRepository = mock(BookingSeatJpaRepository.class);
        BookingRepositoryAdapter adapter = new BookingRepositoryAdapter(bookingJpaRepository, bookingSeatJpaRepository);

        ConstraintViolationException hibernateCause = new ConstraintViolationException(
                "duplicate key value violates unique constraint \"uq_active_booking_seat\"",
                new SQLException("ERROR: duplicate key value violates unique constraint \"uq_active_booking_seat\""),
                "uq_active_booking_seat"
        );
        doThrow(new DataIntegrityViolationException("Constraint violation", hibernateCause))
                .when(bookingSeatJpaRepository).flush();

        Booking booking = new Booking(
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of(new bookingSeat(UUID.randomUUID(), new BigDecimal("100000.00"))),
                new BigDecimal("100000.00")
        );

        assertThrows(SeatAlreadyBookedException.class, () -> adapter.save(booking));
        verify(bookingSeatJpaRepository).flush();
    }

    @Test
    void rethrowsUnrelatedDataIntegrityViolationException() {
        BookingJpaRepository bookingJpaRepository = mock(BookingJpaRepository.class);
        BookingSeatJpaRepository bookingSeatJpaRepository = mock(BookingSeatJpaRepository.class);
        BookingRepositoryAdapter adapter = new BookingRepositoryAdapter(bookingJpaRepository, bookingSeatJpaRepository);

        DataIntegrityViolationException unrelated = new DataIntegrityViolationException("fk_bookings_user violation");
        doThrow(unrelated).when(bookingSeatJpaRepository).flush();

        Booking booking = new Booking(
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of(new bookingSeat(UUID.randomUUID(), new BigDecimal("100000.00"))),
                new BigDecimal("100000.00")
        );

        DataIntegrityViolationException thrown = assertThrows(
                DataIntegrityViolationException.class,
                () -> adapter.save(booking)
        );
        assertSame(unrelated, thrown);
    }

    @Test
    void findBookedSeatIdsInDelegatesToBatchQueryAndShortCircuitsEmptyInput() {
        BookingJpaRepository bookingJpaRepository = mock(BookingJpaRepository.class);
        BookingSeatJpaRepository bookingSeatJpaRepository = mock(BookingSeatJpaRepository.class);
        BookingRepositoryAdapter adapter = new BookingRepositoryAdapter(bookingJpaRepository, bookingSeatJpaRepository);

        UUID showtimeId = UUID.randomUUID();
        UUID seatA = UUID.randomUUID();
        UUID seatB = UUID.randomUUID();
        List<UUID> requested = List.of(seatA, seatB);

        assertEquals(List.of(), adapter.findBookedSeatIds(showtimeId, List.of()));
        verifyNoInteractions(bookingSeatJpaRepository);

        when(bookingSeatJpaRepository.findActiveBookedSeatIdsIn(showtimeId, requested))
                .thenReturn(List.of(seatB));

        assertEquals(List.of(seatB), adapter.findBookedSeatIds(showtimeId, requested));
        verify(bookingSeatJpaRepository).findActiveBookedSeatIdsIn(showtimeId, requested);
    }

    @Test
    void findSummariesByUserIdUsesProjectionPaginationAndNeverQueriesSeats() {
        BookingJpaRepository bookingJpaRepository = mock(BookingJpaRepository.class);
        BookingSeatJpaRepository bookingSeatJpaRepository = mock(BookingSeatJpaRepository.class);
        BookingRepositoryAdapter adapter = new BookingRepositoryAdapter(bookingJpaRepository, bookingSeatJpaRepository);

        UUID userId = UUID.randomUUID();
        BookingSummary summary = new BookingSummary(
                UUID.randomUUID(),
                "BK-1234567890AB",
                userId,
                UUID.randomUUID(),
                BookingStatus.CONFIRMED,
                new BigDecimal("120000.00"),
                PaymentStatus.PENDING,
                Instant.parse("2026-12-06T07:00:00Z"),
                null
        );
        PageRequest expectedRequest = PageRequest.of(1, 20);
        when(bookingJpaRepository.findSummariesByUserId(userId, expectedRequest))
                .thenReturn(new PageImpl<>(List.of(summary), expectedRequest, 21));

        BookingPage page = adapter.findSummariesByUserId(userId, 2, 20);

        assertEquals(List.of(summary), page.items());
        assertEquals(2, page.page());
        assertEquals(20, page.pageSize());
        assertEquals(21, page.totalItems());
        assertEquals(2, page.totalPages());
        verify(bookingJpaRepository).findSummariesByUserId(userId, expectedRequest);
        verifyNoInteractions(bookingSeatJpaRepository);
    }

    @Test
    void findSummariesForAdminDelegatesToProjectionQueryWithoutTouchingSeats() {
        BookingJpaRepository bookingJpaRepository = mock(BookingJpaRepository.class);
        BookingSeatJpaRepository bookingSeatJpaRepository = mock(BookingSeatJpaRepository.class);
        BookingRepositoryAdapter adapter = new BookingRepositoryAdapter(bookingJpaRepository, bookingSeatJpaRepository);

        UUID userId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        BookingSummary summary = new BookingSummary(
                UUID.randomUUID(),
                "BK-ABCDEF123456",
                userId,
                showtimeId,
                BookingStatus.CANCELLED,
                new BigDecimal("100000.00"),
                PaymentStatus.PENDING,
                Instant.parse("2026-12-06T07:00:00Z"),
                Instant.parse("2026-12-06T07:30:00Z")
        );
        PageRequest expectedRequest = PageRequest.of(0, 10);
        when(bookingJpaRepository.findAdminSummaries(BookingStatus.CANCELLED, userId, showtimeId, expectedRequest))
                .thenReturn(new PageImpl<>(List.of(summary), expectedRequest, 1));

        BookingPage page = adapter.findSummariesForAdmin(BookingStatus.CANCELLED, userId, showtimeId, 1, 10);

        assertEquals(List.of(summary), page.items());
        assertEquals(1, page.page());
        assertEquals(10, page.pageSize());
        assertEquals(1, page.totalItems());
        assertEquals(1, page.totalPages());
        verify(bookingJpaRepository).findAdminSummaries(BookingStatus.CANCELLED, userId, showtimeId, expectedRequest);
        verifyNoInteractions(bookingSeatJpaRepository);
    }
}
