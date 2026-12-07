package com.example.cinema.modules.booking.business;

import com.example.cinema.cache.BookedSeatCachePort;
import com.example.cinema.cache.SeatHoldPort;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi;
import com.example.cinema.modules.theater.business.ShowtimeNotFoundException;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatKind;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeMetadata;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeState;
import com.example.cinema.shared.events.BookingCancelledEvent;
import com.example.cinema.shared.events.BookingCreatedEvent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class BookingService {

    private static final BigDecimal VIP_MULTIPLIER = new BigDecimal("1.20");
    private static final Duration CANCELLATION_CUTOFF = Duration.ofMinutes(30);

    private final BookingRepository bookingRepository;
    private final ShowtimeModuleApi showtimeModuleApi;
    private final Clock clock;
    private final TransactionOperations transactionOperations;
    private final BookedSeatCachePort bookedSeatCache;
    private final SeatHoldPort seatHoldPort;
    private final ApplicationEventPublisher eventPublisher;

    @Autowired
    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            ObjectProvider<TransactionOperations> transactionOperationsProvider,
            ObjectProvider<BookedSeatCachePort> bookedSeatCacheProvider,
            ObjectProvider<SeatHoldPort> seatHoldPortProvider,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                Clock.systemUTC(),
                transactionOperationsProvider.getIfAvailable(TransactionOperations::withoutTransaction),
                bookedSeatCacheProvider.getIfAvailable(() -> BookedSeatCachePort.NO_OP),
                seatHoldPortProvider.getIfAvailable(() -> SeatHoldPort.NO_OP),
                eventPublisherProvider.getIfAvailable()
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock
    ) {
        this(bookingRepository, showtimeModuleApi, clock,
                TransactionOperations.withoutTransaction(), BookedSeatCachePort.NO_OP, SeatHoldPort.NO_OP, null);
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations
    ) {
        this(bookingRepository, showtimeModuleApi, clock, transactionOperations,
                BookedSeatCachePort.NO_OP, SeatHoldPort.NO_OP, null);
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations,
            BookedSeatCachePort bookedSeatCache
    ) {
        this(bookingRepository, showtimeModuleApi, clock, transactionOperations,
                bookedSeatCache, SeatHoldPort.NO_OP, null);
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations,
            BookedSeatCachePort bookedSeatCache,
            SeatHoldPort seatHoldPort,
            ApplicationEventPublisher eventPublisher
    ) {
        this.bookingRepository = bookingRepository;
        this.showtimeModuleApi = showtimeModuleApi;
        this.clock = clock;
        this.transactionOperations = transactionOperations != null
                ? transactionOperations
                : TransactionOperations.withoutTransaction();
        this.bookedSeatCache = bookedSeatCache != null ? bookedSeatCache : BookedSeatCachePort.NO_OP;
        this.seatHoldPort = seatHoldPort != null ? seatHoldPort : SeatHoldPort.NO_OP;
        this.eventPublisher = eventPublisher;
    }

    public Booking createBooking(UUID userId, UUID showtimeId, List<UUID> seatIds) {
        validateBookingRequest(userId, showtimeId, seatIds);
        List<UUID> sortedSeatIds = seatIds.stream().sorted().toList();

        SeatHoldPort.BookingAcquisition acquisition = seatHoldPort.acquireForBooking(showtimeId, sortedSeatIds, userId);
        if (acquisition.isConflict()) {
            throw new SeatAlreadyBookedException("Seat has already been booked");
        }

        try {
            List<SeatSnapshot> sortedSeats = validateAndSortSeatSnapshots(
                    showtimeModuleApi.getSeatSnapshots(sortedSeatIds),
                    sortedSeatIds
            );

            Booking saved = transactionOperations.execute(status -> {
                ShowtimeMetadata showtime = showtimeModuleApi.lockShowtimeMetadataForBooking(showtimeId);
                validateShowtime(showtime, showtimeId);
                validateSeatAuditoriums(showtime, sortedSeats);
                validateSeatAvailable(sortedSeatIds, showtimeId);

                List<bookingSeat> bookingSeats = createBookingSeats(showtime, sortedSeats);
                BigDecimal totalAmount = getTotalAmount(bookingSeats);

                Booking booking = new Booking(userId, showtimeId, bookingSeats, totalAmount);
                Booking persisted = bookingRepository.save(booking);
                publishEvent(new BookingCreatedEvent(persisted.getBookingId(), showtimeId, sortedSeatIds));
                return persisted;
            });
            seatHoldPort.markSeatsBooked(showtimeId, sortedSeatIds);
            return saved;
        } catch (RuntimeException ex) {
            boolean restorePreviousHolds = !(ex instanceof SeatAlreadyBookedException);
            seatHoldPort.releaseBookingLock(showtimeId, acquisition, restorePreviousHolds);
            throw ex;
        }
    }

    private void validateSeatAvailable(List<UUID> seatIds, UUID showtimeId) {
        if (!bookingRepository.findBookedSeatIds(showtimeId, seatIds).isEmpty()) {
            throw new SeatAlreadyBookedException("Seat has already been booked");
        }
    }

    @Transactional
    public void deleteBooking(Booking booking) {
        bookingRepository.deleteById(booking.getBookingId());
    }

    @Transactional
    public void cancelBooking(UUID userId, UUID bookingId) {
        if (userId == null || bookingId == null) {
            throw new IllegalArgumentException("userId and bookingId must not be null");
        }
        Booking booking = bookingRepository.findByIdAndUserIdForUpdate(bookingId, userId)
                .orElseThrow(() -> new BookingNotFoundException(bookingId));

        if (booking.getStatus() == BookingStatus.CANCELLED) {
            throw new BookingCannotBeCancelledException("Booking has already been cancelled");
        }

        ShowtimeMetadata showtime = showtimeModuleApi.getShowtimeMetadata(booking.getShowtimeId());
        Instant now = clock.instant();
        if (showtime == null
                || showtime.startsAt() == null
                || now.isAfter(showtime.startsAt().minus(CANCELLATION_CUTOFF))) {
            throw new BookingCannotBeCancelledException(
                    "Bookings can only be cancelled at least 30 minutes before showtime");
        }

        bookingRepository.cancel(booking, now);
        List<UUID> releasedSeatIds = booking.getSeats().stream()
                .map(bookingSeat::getSeatId)
                .toList();
        publishEvent(new BookingCancelledEvent(booking.getBookingId(), booking.getShowtimeId(), releasedSeatIds));
    }

    private void publishEvent(Object event) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(event);
        }
    }

    public List<Booking> getBookingsByUserId(UUID userId) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        return bookingRepository.findAllByUserId(userId);
    }

    public Booking getBookingByUserId(UUID userId, UUID bookingId) {
        if (userId == null || bookingId == null) {
            throw new IllegalArgumentException("userId and bookingId must not be null");
        }
        return bookingRepository.findByIdAndUserId(bookingId, userId)
                .orElseThrow(() -> new BookingNotFoundException(bookingId));
    }

    @Transactional(readOnly = true)
    public List<SeatAvailability> getSeatAvailability(UUID showtimeId) {
        SeatAvailabilitySummary summary = getSeatAvailabilitySummary(showtimeId);
        List<SeatSnapshot> seats = summary.seats();
        Set<UUID> bookedSeats = summary.bookedSeatIds();
        List<SeatAvailability> availability = new ArrayList<>(seats.size());
        for (int i = 0; i < seats.size(); i++) {
            SeatSnapshot seat = seats.get(i);
            availability.add(new SeatAvailability(seat, bookedSeats.contains(seat.seatId())));
        }
        return availability;
    }

    public SeatAvailabilitySummary getSeatAvailabilitySummary(UUID showtimeId) {
        List<SeatSnapshot> seats = showtimeModuleApi.findShowtimeSeats(showtimeId)
                .orElseThrow(() -> new ShowtimeNotFoundException(showtimeId));
        Set<UUID> bookedSeats = bookedSeatCache.getOrLoad(
                showtimeId,
                () -> bookingRepository.findBookedSeatIdSet(showtimeId));
        return new SeatAvailabilitySummary(seats, bookedSeats);
    }

    private BigDecimal getTotalAmount(List<bookingSeat> seats) {
        BigDecimal total = BigDecimal.ZERO;
        for (bookingSeat seat : seats) {
            total = total.add(seat.getPrice());
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private List<bookingSeat> createBookingSeats(
            ShowtimeMetadata showtime,
            List<SeatSnapshot> sortedSeats
    ) {
        return sortedSeats.stream()
                .map(seatSnapshot -> new bookingSeat(
                        seatSnapshot.seatId(),
                        calculateSeatPrice(showtime.basePrice(), seatSnapshot.type())))
                .toList();
    }

    private void validateBookingRequest(
            UUID userId,
            UUID showtimeId,
            List<UUID> seatIds
    ) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        if (showtimeId == null) {
            throw new IllegalArgumentException("showtimeId must not be null");
        }
        if (seatIds == null || seatIds.isEmpty() || seatIds.size() > 8) {
            throw new IllegalArgumentException("Booking must contain from 1 to 8 seats");
        }
        if (seatIds.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("seatIds must not contain null");
        }
        if (new HashSet<>(seatIds).size() != seatIds.size()) {
            throw new IllegalArgumentException("seatIds must not contain duplicate IDs");
        }
    }

    private void validateShowtime(ShowtimeMetadata showtime, UUID showtimeId) {
        if (showtime == null || !showtimeId.equals(showtime.showtimeId())) {
            throw new IllegalArgumentException("Showtime was not found");
        }
        if (showtime.status() != ShowtimeState.SCHEDULED) {
            throw new IllegalArgumentException("Showtime is not available for booking");
        }
        if (showtime.startsAt() == null || !showtime.startsAt().isAfter(clock.instant())) {
            throw new IllegalArgumentException("Showtime has already started");
        }
        if (showtime.auditoriumId() == null) {
            throw new IllegalArgumentException("Showtime auditorium is missing");
        }
        if (showtime.basePrice() == null || showtime.basePrice().signum() <= 0) {
            throw new IllegalArgumentException("Showtime base price must be positive");
        }
    }

    private List<SeatSnapshot> validateAndSortSeatSnapshots(
            List<SeatSnapshot> seatSnapshots,
            List<UUID> requestedSeatIds
    ) {
        if (seatSnapshots == null || seatSnapshots.size() != requestedSeatIds.size()) {
            throw new IllegalArgumentException("Theater did not return every requested seat");
        }

        Set<UUID> requestedSet = new HashSet<>(requestedSeatIds);
        Set<UUID> returnedSeatIds = new HashSet<>();
        for (SeatSnapshot seatSnapshot : seatSnapshots) {
            if (seatSnapshot == null
                    || seatSnapshot.seatId() == null
                    || !requestedSet.contains(seatSnapshot.seatId())
                    || !returnedSeatIds.add(seatSnapshot.seatId())) {
                throw new IllegalArgumentException("Theater returned an invalid seat list");
            }
            if (seatSnapshot.type() == null) {
                throw new IllegalArgumentException("Seat type is missing");
            }
        }
        return seatSnapshots.stream()
                .sorted(Comparator.comparing(SeatSnapshot::seatId))
                .toList();
    }

    private void validateSeatAuditoriums(
            ShowtimeMetadata showtime,
            List<SeatSnapshot> seatSnapshots
    ) {
        for (SeatSnapshot seatSnapshot : seatSnapshots) {
            if (!showtime.auditoriumId().equals(seatSnapshot.auditoriumId())) {
                throw new IllegalArgumentException("Seat does not belong to showtime auditorium");
            }
        }
    }

    private BigDecimal calculateSeatPrice(BigDecimal basePrice, SeatKind seatType) {
        BigDecimal price = seatType == SeatKind.VIP
                ? basePrice.multiply(VIP_MULTIPLIER)
                : basePrice;
        return price.setScale(2, RoundingMode.HALF_UP);
    }
}
