package com.example.cinema.unit.booking;

import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingCannotBeCancelledException;
import com.example.cinema.modules.booking.business.BookingNotFoundException;
import com.example.cinema.modules.booking.business.BookingPage;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.IdempotencyConflictException;
import com.example.cinema.modules.booking.business.PaymentStatus;
import com.example.cinema.modules.booking.business.SeatAlreadyBookedException;
import com.example.cinema.modules.booking.business.bookingSeat;
import com.example.cinema.modules.booking.business.event.BookingCancelledEvent;
import com.example.cinema.modules.booking.business.event.BookingCreatedEvent;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatKind;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeMetadata;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeState;
import com.example.cinema.modules.theater.business.AuditoriumRepository;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatRepository;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.Showtime;
import com.example.cinema.modules.theater.business.ShowtimeRepository;
import com.example.cinema.modules.theater.business.ShowtimeService;
import com.example.cinema.modules.theater.business.ShowtimeStatus;
import com.example.cinema.modules.movie.business.MovieModuleApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BookingServiceTest {

    private static final Instant NOW = Instant.parse("2026-09-30T10:00:00Z");

    private final UUID userId = UUID.randomUUID();
    private final UUID showtimeId = UUID.randomUUID();
    private final UUID auditoriumId = UUID.randomUUID();
    private final UUID standardSeatId = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final UUID vipSeatId = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private FakeBookingRepository bookingRepository;
    private FakeShowtimeModuleApi theaterApi;
    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        bookingRepository = new FakeBookingRepository();
        theaterApi = new FakeShowtimeModuleApi();
        theaterApi.setShowtimeSnapshot(new ShowtimeSnapshot(
                showtimeId,
                auditoriumId,
                NOW.plusSeconds(3_600),
                new BigDecimal("100000.00"),
                ShowtimeState.SCHEDULED,
                List.of()
        ));
        theaterApi.setSeats(List.of(
                new SeatSnapshot(standardSeatId, auditoriumId, "A", 1, SeatKind.STANDARD),
                new SeatSnapshot(vipSeatId, auditoriumId, "A", 2, SeatKind.VIP)
        ));
        bookingService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void createsBookingWithCorrectSeatPricesAndTotal() {
        Booking booking = bookingService.createBooking(
                userId,
                showtimeId,
                List.of(standardSeatId, vipSeatId)
        );

        assertNotNull(booking.getBookingId());
        assertNotNull(booking.getBookingCode());
        assertEquals(BookingStatus.CONFIRMED, booking.getStatus());
        assertEquals(null, booking.getCancelledAt());
        assertEquals(null, booking.getSeats().get(0).getReleasedAt());
        assertEquals(userId, booking.getUserId());
        assertEquals(showtimeId, booking.getShowtimeId());
        assertEquals(2, booking.getSeats().size());
        assertEquals(new BigDecimal("100000.00"), booking.getSeats().get(0).getPrice());
        assertEquals(new BigDecimal("120000.00"), booking.getSeats().get(1).getPrice());
        assertEquals(new BigDecimal("220000.00"), booking.getTotalAmount());
        assertEquals(1, bookingRepository.getBookingCount());
        assertEquals(1, bookingRepository.getBatchBookedSeatLookupCount());
        assertEquals(0, bookingRepository.getSingleSeatExistsLookupCount());
        assertEquals(1, theaterApi.getLockMetadataCallCount());
        assertEquals(0, theaterApi.getFullSnapshotCallCount());
    }

    @Test
    void rejectsEmptySeatList() {
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, List.of()));
    }

    @Test
    void rejectsMoreThanEightSeats() {
        List<UUID> nineSeatIds = List.of(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()
        );

        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, nineSeatIds));
    }

    @Test
    void rejectsDuplicateSeatIds() {
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(
                        userId,
                        showtimeId,
                        List.of(standardSeatId, standardSeatId)
                ));
    }

    @Test
    void rejectsCancelledShowtime() {
        theaterApi.setShowtimeSnapshot(new ShowtimeSnapshot(
                showtimeId,
                auditoriumId,
                NOW.plusSeconds(3_600),
                new BigDecimal("100000.00"),
                ShowtimeState.CANCELLED,
                List.of()
        ));

        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, List.of(standardSeatId)));
    }

    @Test
    void rejectsShowtimeThatHasStarted() {
        theaterApi.setShowtimeSnapshot(new ShowtimeSnapshot(
                showtimeId,
                auditoriumId,
                NOW,
                new BigDecimal("100000.00"),
                ShowtimeState.SCHEDULED,
                List.of()
        ));

        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, List.of(standardSeatId)));
    }

    @Test
    void rejectsSeatThatDoesNotBelongToShowtime() {
        theaterApi.setSeats(List.of(
                new SeatSnapshot(UUID.randomUUID(), auditoriumId, "A", 1, SeatKind.STANDARD)
        ));

        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, List.of(standardSeatId)));
    }

    @Test
    void rejectsSeatThatTheaterDoesNotReturn() {
        UUID unknownSeatId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, List.of(unknownSeatId)));
    }

    @Test
    void rejectsSeatAlreadyBookedForSameShowtime() {
        bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));

        assertThrows(SeatAlreadyBookedException.class,
                () -> bookingService.createBooking(UUID.randomUUID(), showtimeId, List.of(standardSeatId)));
    }

    @Test
    void multiSeatBookingFailsAtomicallyWhenAnySeatIsAlreadyBooked() {
        bookingService.createBooking(userId, showtimeId, List.of(vipSeatId));

        assertThrows(SeatAlreadyBookedException.class,
                () -> bookingService.createBooking(
                        UUID.randomUUID(),
                        showtimeId,
                        List.of(standardSeatId, vipSeatId)
                ));
        assertEquals(1, bookingRepository.getBookingCount());
        assertEquals(false, bookingRepository.existsByShowtimeIdAndSeatId(showtimeId, standardSeatId));
        assertEquals(true, bookingRepository.existsByShowtimeIdAndSeatId(showtimeId, vipSeatId));
    }

    @Test
    void canBookSeatAgainAfterDeletingPreviousBooking() {
        Booking firstBooking = bookingService.createBooking(
                userId,
                showtimeId,
                List.of(standardSeatId)
        );

        bookingService.deleteBooking(firstBooking);

        Booking newBooking = assertDoesNotThrow(() -> bookingService.createBooking(
                UUID.randomUUID(),
                showtimeId,
                List.of(standardSeatId)
        ));

        assertNotNull(newBooking.getBookingId());
        assertEquals(1, bookingRepository.getBookingCount());
    }

    @Test
    void cancellationRequiresOwnershipAndReleasesSeats() {
        Booking booking = bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));

        assertThrows(BookingNotFoundException.class,
                () -> bookingService.cancelBooking(UUID.randomUUID(), booking.getBookingId()));
        assertEquals(1, bookingRepository.getBookingCount());

        bookingService.cancelBooking(userId, booking.getBookingId());
        assertEquals(1, bookingRepository.getBookingCount());
        Booking cancelled = bookingService.getBookingByUserId(userId, booking.getBookingId());
        assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
        assertEquals(NOW, cancelled.getCancelledAt());
        assertEquals(NOW, cancelled.getSeats().get(0).getReleasedAt());
        assertDoesNotThrow(() -> bookingService.createBooking(UUID.randomUUID(), showtimeId, List.of(standardSeatId)));
    }

    @Test
    void rejectsCancellingAlreadyCancelledBooking() {
        Booking booking = bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));
        bookingService.cancelBooking(userId, booking.getBookingId());

        assertThrows(BookingCannotBeCancelledException.class,
                () -> bookingService.cancelBooking(userId, booking.getBookingId()));
    }

    @Test
    void allowsCancellationAtExactlyThirtyMinutesBeforeShowtime() {
        theaterApi.setShowtimeSnapshot(new ShowtimeSnapshot(
                showtimeId,
                auditoriumId,
                NOW.plusSeconds(1_800),
                new BigDecimal("100000.00"),
                ShowtimeState.SCHEDULED,
                List.of()
        ));
        Booking booking = bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));

        assertDoesNotThrow(() -> bookingService.cancelBooking(userId, booking.getBookingId()));
        assertEquals(BookingStatus.CANCELLED,
                bookingService.getBookingByUserId(userId, booking.getBookingId()).getStatus());
    }

    @Test
    void rejectsCancellationLessThanThirtyMinutesBeforeShowtime() {
        theaterApi.setShowtimeSnapshot(new ShowtimeSnapshot(
                showtimeId,
                auditoriumId,
                NOW.plusSeconds(1_799),
                new BigDecimal("100000.00"),
                ShowtimeState.SCHEDULED,
                List.of()
        ));
        Booking booking = bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));

        assertThrows(BookingCannotBeCancelledException.class,
                () -> bookingService.cancelBooking(userId, booking.getBookingId()));
        assertEquals(BookingStatus.CONFIRMED,
                bookingService.getBookingByUserId(userId, booking.getBookingId()).getStatus());
    }

    @Test
    void rejectsSeatFromAnotherAuditoriumEvenWhenItAppearsInShowtimeSeatList() {
        theaterApi.setSeats(List.of(new SeatSnapshot(standardSeatId, UUID.randomUUID(), "A", 1, SeatKind.STANDARD)));
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.createBooking(userId, showtimeId, List.of(standardSeatId)));
        assertEquals(0, bookingRepository.getBookingCount());
    }

    @Test
    void bookingGuardRejectsConfirmedBookingsAndAllowsShowtimesWithoutBookings() {
        var guard = new com.example.cinema.modules.booking.business.BookingShowtimeCancellationGuard(bookingRepository);
        assertDoesNotThrow(() -> guard.checkCancellationAllowed(showtimeId));
        Booking booking = bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));
        assertThrows(com.example.cinema.modules.theater.business.ShowtimeHasBookingsException.class,
                () -> guard.checkCancellationAllowed(showtimeId));
        bookingService.deleteBooking(booking);
        assertDoesNotThrow(() -> guard.checkCancellationAllowed(showtimeId));

        Booking cancelledBooking = new Booking(
                UUID.randomUUID(),
                "BK-CANCELLED001",
                userId,
                showtimeId,
                List.of(new bookingSeat(standardSeatId, new BigDecimal("100000.00"), NOW)),
                new BigDecimal("100000.00"),
                NOW,
                PaymentStatus.PENDING,
                BookingStatus.CANCELLED,
                NOW
        );
        bookingRepository.save(cancelledBooking);
        assertDoesNotThrow(() -> guard.checkCancellationAllowed(showtimeId));
    }

    @Test
    void seatAvailabilityCombinesTheaterLayoutWithBookedSeats() {
        bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));
        var seats = bookingService.getSeatAvailability(showtimeId);
        assertEquals(2, seats.size());
        assertEquals(standardSeatId, seats.get(0).seat().seatId());
        assertEquals(true, seats.get(0).booked());
        assertEquals(false, seats.get(1).booked());

        var summary = bookingService.getSeatAvailabilitySummary(showtimeId);
        assertEquals(2, summary.seats().size());
        assertEquals(java.util.Set.of(standardSeatId), summary.bookedSeatIds());

        assertThrows(com.example.cinema.modules.theater.business.ShowtimeNotFoundException.class,
                () -> bookingService.getSeatAvailability(UUID.randomUUID()));
        assertThrows(com.example.cinema.modules.theater.business.ShowtimeNotFoundException.class,
                () -> bookingService.getSeatAvailabilitySummary(UUID.randomUUID()));
    }

    @Test
    void createAndCancelBookingDoNotLoadAuditoriumSeatLayoutFromTheater() {
        ShowtimeRepository showtimeRepository = Mockito.mock(ShowtimeRepository.class);
        SeatRepository seatRepository = Mockito.mock(SeatRepository.class);
        ShowtimeService realTheaterService = new ShowtimeService(
                showtimeRepository,
                Mockito.mock(AuditoriumRepository.class),
                seatRepository,
                Mockito.mock(MovieModuleApi.class),
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        Showtime scheduledShowtime = new Showtime(
                showtimeId,
                UUID.randomUUID(),
                auditoriumId,
                NOW.plusSeconds(3_600),
                NOW.plusSeconds(10_800),
                new BigDecimal("100000.00"),
                ShowtimeStatus.SCHEDULED,
                NOW,
                NOW
        );
        Mockito.when(showtimeRepository.findByIdForShare(showtimeId))
                .thenReturn(java.util.Optional.of(scheduledShowtime));
        Mockito.when(showtimeRepository.findById(showtimeId))
                .thenReturn(java.util.Optional.of(scheduledShowtime));
        Mockito.when(seatRepository.findByIds(List.of(standardSeatId, vipSeatId)))
                .thenReturn(List.of(
                        new Seat(standardSeatId, auditoriumId, "A", 1, SeatType.STANDARD),
                        new Seat(vipSeatId, auditoriumId, "A", 2, SeatType.VIP)
                ));

        BookingService wiredBookingService = new BookingService(
                bookingRepository,
                realTheaterService,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );

        Booking booking = wiredBookingService.createBooking(
                userId,
                showtimeId,
                List.of(standardSeatId, vipSeatId)
        );
        wiredBookingService.cancelBooking(userId, booking.getBookingId());

        Mockito.verify(showtimeRepository).findByIdForShare(showtimeId);
        Mockito.verify(showtimeRepository, Mockito.never()).findByIdForUpdate(Mockito.any());
        Mockito.verify(seatRepository, Mockito.never()).findByAuditoriumId(Mockito.any());
        Mockito.verify(seatRepository, Mockito.times(1)).findByIds(List.of(standardSeatId, vipSeatId));
        assertEquals(1, bookingRepository.getBatchBookedSeatLookupCount());
        assertEquals(0, bookingRepository.getSingleSeatExistsLookupCount());
    }

    @Test
    void showtimeMetadataRejectsNegativeBasePrice() {
        assertThrows(IllegalArgumentException.class, () -> new ShowtimeMetadata(
                showtimeId,
                auditoriumId,
                NOW.plusSeconds(3_600),
                new BigDecimal("-0.01"),
                ShowtimeState.SCHEDULED
        ));
    }

    @Test
    void sortsSeatIdsAscendingForAvailabilityCheckAndPersistence() {
        theaterApi.setSeats(List.of(
                new SeatSnapshot(vipSeatId, auditoriumId, "A", 2, SeatKind.VIP),
                new SeatSnapshot(standardSeatId, auditoriumId, "A", 1, SeatKind.STANDARD)
        ));

        Booking booking = bookingService.createBooking(
                userId,
                showtimeId,
                List.of(vipSeatId, standardSeatId)
        );

        assertEquals(List.of(standardSeatId, vipSeatId), bookingRepository.getLastBatchBookedSeatLookupIds());
        assertEquals(
                List.of(standardSeatId, vipSeatId),
                booking.getSeats().stream().map(bookingSeat::getSeatId).toList()
        );
    }

    @Test
    void createBookingFetchesSeatsOutsideTransactionAndLocksInsideTransaction() {
        List<String> events = new ArrayList<>();
        TransactionOperations recordingTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                events.add("tx:begin");
                T result = action.doInTransaction(new SimpleTransactionStatus());
                events.add("tx:commit");
                return result;
            }
        };
        com.example.cinema.modules.theater.business.ShowtimeModuleApi recordingTheaterApi =
                new com.example.cinema.modules.theater.business.ShowtimeModuleApi() {
                    @Override
                    public ShowtimeSnapshot getShowtimeSnapshot(UUID id) {
                        return theaterApi.getShowtimeSnapshot(id);
                    }

                    @Override
                    public ShowtimeSnapshot lockShowtimeForBooking(UUID id) {
                        return theaterApi.lockShowtimeForBooking(id);
                    }

                    @Override
                    public ShowtimeMetadata lockShowtimeMetadataForBooking(UUID id) {
                        events.add("theater:lockMetadata");
                        return theaterApi.lockShowtimeMetadataForBooking(id);
                    }

                    @Override
                    public List<SeatSnapshot> getSeatSnapshots(List<UUID> seatIds) {
                        events.add("theater:getSeats");
                        return theaterApi.getSeatSnapshots(seatIds);
                    }
                };

        BookingService leanService = new BookingService(
                bookingRepository,
                recordingTheaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                recordingTx
        );

        leanService.createBooking(userId, showtimeId, List.of(vipSeatId, standardSeatId));

        assertEquals(
                List.of("theater:getSeats", "tx:begin", "theater:lockMetadata", "tx:commit"),
                events
        );
    }

    @Test
    void createBookingDoesNotOpenTransactionWhenRequestOrSeatLookupIsInvalid() {
        List<String> txCalls = new ArrayList<>();
        TransactionOperations recordingTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                txCalls.add("tx:begin");
                return action.doInTransaction(new SimpleTransactionStatus());
            }
        };

        BookingService leanService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                recordingTx
        );

        assertThrows(IllegalArgumentException.class,
                () -> leanService.createBooking(userId, showtimeId, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> leanService.createBooking(userId, showtimeId, List.of(UUID.randomUUID())));
        assertEquals(List.of(), txCalls);
    }

    @Test
    void getBookingSummariesByUserIdReturnsPaginatedSummariesOrderedNewestFirst() {
        UUID otherUserId = UUID.randomUUID();
        Booking oldest = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000101"),
                userId,
                showtimeId,
                List.of(new bookingSeat(standardSeatId, new BigDecimal("100000.00"))),
                new BigDecimal("100000.00"),
                NOW.minusSeconds(300),
                PaymentStatus.PENDING
        );
        Booking middle = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000102"),
                userId,
                showtimeId,
                List.of(new bookingSeat(vipSeatId, new BigDecimal("120000.00"))),
                new BigDecimal("120000.00"),
                NOW.minusSeconds(200),
                PaymentStatus.PAID
        );
        Booking newest = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000103"),
                userId,
                showtimeId,
                List.of(new bookingSeat(UUID.randomUUID(), new BigDecimal("100000.00"))),
                new BigDecimal("100000.00"),
                NOW.minusSeconds(100),
                PaymentStatus.PENDING
        );
        Booking otherUserBooking = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000104"),
                otherUserId,
                showtimeId,
                List.of(new bookingSeat(UUID.randomUUID(), new BigDecimal("100000.00"))),
                new BigDecimal("100000.00"),
                NOW,
                PaymentStatus.PENDING
        );
        bookingRepository.save(oldest);
        bookingRepository.save(middle);
        bookingRepository.save(newest);
        bookingRepository.save(otherUserBooking);

        BookingPage page1 = bookingService.getBookingSummariesByUserId(userId, 1, 2);
        assertEquals(2, page1.items().size());
        assertEquals(newest.getBookingId(), page1.items().get(0).bookingId());
        assertEquals(middle.getBookingId(), page1.items().get(1).bookingId());
        assertEquals(1, page1.page());
        assertEquals(2, page1.pageSize());
        assertEquals(3, page1.totalItems());
        assertEquals(2, page1.totalPages());

        BookingPage page2 = bookingService.getBookingSummariesByUserId(userId, 2, 2);
        assertEquals(1, page2.items().size());
        assertEquals(oldest.getBookingId(), page2.items().get(0).bookingId());
    }

    @Test
    void getBookingSummariesByUserIdRejectsInvalidPaginationOrNullUser() {
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.getBookingSummariesByUserId(null, 1, 20));
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.getBookingSummariesByUserId(userId, 0, 20));
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.getBookingSummariesByUserId(userId, 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.getBookingSummariesByUserId(userId, 1, BookingService.MAX_PAGE_SIZE + 1));
    }

    @Test
    void adminCanViewAndCancelAnyUsersBookingWhileNonOwnerCannot() {
        Booking booking = bookingService.createBooking(userId, showtimeId, List.of(standardSeatId));
        UUID otherCustomerId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        assertThrows(BookingNotFoundException.class,
                () -> bookingService.getBooking(otherCustomerId, booking.getBookingId(), false));
        assertThrows(BookingNotFoundException.class,
                () -> bookingService.cancelBooking(otherCustomerId, booking.getBookingId(), false));

        Booking fetchedByAdmin = bookingService.getBooking(adminId, booking.getBookingId(), true);
        assertEquals(booking.getBookingId(), fetchedByAdmin.getBookingId());

        bookingService.cancelBooking(adminId, booking.getBookingId(), true);
        Booking cancelled = bookingService.getBooking(adminId, booking.getBookingId(), true);
        assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
        assertEquals(List.of(), bookingRepository.findBookedSeatIds(showtimeId));
    }

    @Test
    void getAdminBookingSummariesFiltersByStatusUserAndShowtimeWithPagination() {
        UUID otherUserId = UUID.randomUUID();
        UUID otherShowtimeId = UUID.randomUUID();

        Booking confirmedUser1 = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000201"),
                userId,
                showtimeId,
                List.of(new bookingSeat(standardSeatId, new BigDecimal("100000.00"))),
                new BigDecimal("100000.00"),
                NOW.minusSeconds(300),
                PaymentStatus.PENDING
        );
        Booking cancelledUser1 = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000202"),
                userId,
                otherShowtimeId,
                List.of(new bookingSeat(vipSeatId, new BigDecimal("120000.00"))),
                new BigDecimal("120000.00"),
                NOW.minusSeconds(200),
                PaymentStatus.PAID
        ).cancel(NOW.minusSeconds(150));
        Booking confirmedUser2 = new Booking(
                UUID.fromString("00000000-0000-0000-0000-000000000203"),
                otherUserId,
                showtimeId,
                List.of(new bookingSeat(UUID.randomUUID(), new BigDecimal("100000.00"))),
                new BigDecimal("100000.00"),
                NOW.minusSeconds(100),
                PaymentStatus.PENDING
        );
        bookingRepository.save(confirmedUser1);
        bookingRepository.save(cancelledUser1);
        bookingRepository.save(confirmedUser2);

        BookingPage all = bookingService.getAdminBookingSummaries(null, null, null, 1, 2);
        assertEquals(3, all.totalItems());
        assertEquals(2, all.totalPages());
        assertEquals(2, all.items().size());
        assertEquals(confirmedUser2.getBookingId(), all.items().get(0).bookingId());

        BookingPage onlyCancelled = bookingService.getAdminBookingSummaries(BookingStatus.CANCELLED, null, null, 1, 20);
        assertEquals(1, onlyCancelled.totalItems());
        assertEquals(cancelledUser1.getBookingId(), onlyCancelled.items().get(0).bookingId());

        BookingPage byShowtimeAndStatus = bookingService.getAdminBookingSummaries(
                BookingStatus.CONFIRMED, null, showtimeId, 1, 20);
        assertEquals(2, byShowtimeAndStatus.totalItems());

        BookingPage byAllFilters = bookingService.getAdminBookingSummaries(
                BookingStatus.CONFIRMED, userId, showtimeId, 1, 20);
        assertEquals(1, byAllFilters.totalItems());
        assertEquals(confirmedUser1.getBookingId(), byAllFilters.items().get(0).bookingId());

        assertThrows(IllegalArgumentException.class,
                () -> bookingService.getAdminBookingSummaries(null, null, null, 0, 20));
        assertThrows(IllegalArgumentException.class,
                () -> bookingService.getAdminBookingSummaries(null, null, null, 1, 101));
    }

    @Test
    void publishesBookingCreatedAndCancelledEventsOnlyOnSuccess() {
        List<Object> publishedEvents = new ArrayList<>();
        BookingService eventService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                publishedEvents::add
        );

        Booking booking = eventService.createBooking(userId, showtimeId, List.of(vipSeatId, standardSeatId));
        assertEquals(1, publishedEvents.size());
        BookingCreatedEvent createdEvent = (BookingCreatedEvent) publishedEvents.get(0);
        assertEquals(booking.getBookingId(), createdEvent.bookingId());
        assertEquals(showtimeId, createdEvent.showtimeId());
        assertEquals(userId, createdEvent.userId());
        assertEquals(List.of(standardSeatId, vipSeatId), createdEvent.seatIds());
        assertEquals(NOW, createdEvent.occurredAt());

        assertThrows(SeatAlreadyBookedException.class,
                () -> eventService.createBooking(UUID.randomUUID(), showtimeId, List.of(standardSeatId)));
        assertEquals(1, publishedEvents.size());

        eventService.cancelBooking(userId, booking.getBookingId());
        assertEquals(2, publishedEvents.size());
        BookingCancelledEvent cancelledEvent = (BookingCancelledEvent) publishedEvents.get(1);
        assertEquals(booking.getBookingId(), cancelledEvent.bookingId());
        assertEquals(showtimeId, cancelledEvent.showtimeId());
        assertEquals(userId, cancelledEvent.userId());
        assertEquals(List.of(standardSeatId, vipSeatId), cancelledEvent.releasedSeatIds());
        assertEquals(NOW, cancelledEvent.occurredAt());

        assertThrows(BookingCannotBeCancelledException.class,
                () -> eventService.cancelBooking(userId, booking.getBookingId()));
        assertEquals(2, publishedEvents.size());
    }

    @Test
    void createBookingReplaysExistingBookingForSameIdempotencyKeyAndPayloadWithoutRelocking() {
        FakeBookingIdempotencyRepository idempotencyRepo = new FakeBookingIdempotencyRepository();
        List<Object> publishedEvents = new ArrayList<>();
        BookingService idempotentService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                publishedEvents::add,
                idempotencyRepo,
                true
        );

        Booking first = idempotentService.createBooking(
                userId, showtimeId, List.of(standardSeatId, vipSeatId), "idem-key-1"
        );
        int locksAfterFirst = theaterApi.getLockMetadataCallCount();

        // Retry with reversed seat order — canonical SHA-256 hash matches because seatIds are sorted
        Booking replay = idempotentService.createBooking(
                userId, showtimeId, List.of(vipSeatId, standardSeatId), "  idem-key-1  "
        );

        assertEquals(first.getBookingId(), replay.getBookingId());
        assertEquals(1, bookingRepository.getBookingCount());
        assertEquals(locksAfterFirst, theaterApi.getLockMetadataCallCount());
        assertEquals(1, publishedEvents.size());
    }

    @Test
    void createBookingRejectsSameIdempotencyKeyWithDifferentPayload() {
        FakeBookingIdempotencyRepository idempotencyRepo = new FakeBookingIdempotencyRepository();
        BookingService idempotentService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                event -> {},
                idempotencyRepo,
                true
        );

        idempotentService.createBooking(userId, showtimeId, List.of(standardSeatId), "idem-key-2");

        assertThrows(IdempotencyConflictException.class, () -> idempotentService.createBooking(
                userId, showtimeId, List.of(vipSeatId), "idem-key-2"
        ));
        assertEquals(1, bookingRepository.getBookingCount());
    }

    @Test
    void createBookingIsolatesIdempotencyKeyPerUserAndAllowsReuseAfterTtlExpiration() {
        FakeBookingIdempotencyRepository idempotencyRepo = new FakeBookingIdempotencyRepository();
        BookingService serviceAtNow = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                event -> {},
                idempotencyRepo,
                true
        );

        UUID otherUserId = UUID.randomUUID();
        Booking user1First = serviceAtNow.createBooking(userId, showtimeId, List.of(standardSeatId), "shared-key");
        Booking user2First = serviceAtNow.createBooking(otherUserId, showtimeId, List.of(vipSeatId), "shared-key");
        assertNotEquals(user1First.getBookingId(), user2First.getBookingId());

        // Advance clock 24h so key expires (with a showtime further in the future)
        UUID laterShowtimeId = UUID.randomUUID();
        theaterApi.setShowtimeSnapshot(new ShowtimeSnapshot(
                laterShowtimeId,
                auditoriumId,
                NOW.plusSeconds(100_000),
                new BigDecimal("100000.00"),
                ShowtimeState.SCHEDULED,
                List.of(new SeatSnapshot(standardSeatId, auditoriumId, "A", 1, SeatKind.STANDARD))
        ));
        BookingService serviceAfter24h = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW.plusSeconds(86_400), ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                event -> {},
                idempotencyRepo,
                true
        );

        Booking renewed = serviceAfter24h.createBooking(userId, laterShowtimeId, List.of(standardSeatId), "shared-key");
        assertNotEquals(user1First.getBookingId(), renewed.getBookingId());
        assertEquals(3, bookingRepository.getBookingCount());
    }

    @Test
    void createBookingSkipsIdempotencyWhenHeaderAbsentOrFeatureDisabledAndRejectsTooLongKey() {
        FakeBookingIdempotencyRepository idempotencyRepo = new FakeBookingIdempotencyRepository();
        BookingService enabledService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                event -> {},
                idempotencyRepo,
                true
        );

        enabledService.createBooking(userId, showtimeId, List.of(standardSeatId), "   ");
        assertEquals(0, idempotencyRepo.getInteractionCount());

        assertThrows(IllegalArgumentException.class, () -> enabledService.createBooking(
                userId, showtimeId, List.of(vipSeatId), "k".repeat(BookingService.MAX_IDEMPOTENCY_KEY_LENGTH + 1)
        ));
        assertEquals(0, idempotencyRepo.getInteractionCount());

        BookingService disabledService = new BookingService(
                bookingRepository,
                theaterApi,
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                event -> {},
                idempotencyRepo,
                false
        );
        disabledService.createBooking(userId, showtimeId, List.of(vipSeatId), "ignored-when-disabled");
        assertEquals(0, idempotencyRepo.getInteractionCount());
    }
}
