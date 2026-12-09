package com.example.cinema.modules.booking.business;

import com.example.cinema.cache.BookedSeatCachePort;
import com.example.cinema.cache.SeatHoldPort;
import com.example.cinema.modules.booking.business.event.BookingCancelledEvent;
import com.example.cinema.modules.booking.business.event.BookingCreatedEvent;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi;
import com.example.cinema.modules.theater.business.ShowtimeNotFoundException;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatKind;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeMetadata;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeState;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class BookingService {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;
    public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private static final BigDecimal VIP_MULTIPLIER = new BigDecimal("1.20");
    private static final Duration CANCELLATION_CUTOFF = Duration.ofMinutes(30);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final int CREATED_STATUS = 201;

    private static final ApplicationEventPublisher NO_OP_EVENT_PUBLISHER = event -> {};

    private final BookingRepository bookingRepository;
    private final ShowtimeModuleApi showtimeModuleApi;
    private final Clock clock;
    private final TransactionOperations transactionOperations;
    private final BookedSeatCachePort bookedSeatCache;
    private final SeatHoldPort seatHoldPort;
    private final ApplicationEventPublisher eventPublisher;
    private final BookingIdempotencyRepository idempotencyRepository;
    private final boolean idempotencyEnabled;

    @Autowired
    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            ObjectProvider<TransactionOperations> transactionOperationsProvider,
            ObjectProvider<BookedSeatCachePort> bookedSeatCacheProvider,
            ObjectProvider<SeatHoldPort> seatHoldPortProvider,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider,
            ObjectProvider<BookingIdempotencyRepository> idempotencyRepositoryProvider,
            @Value("${cinema.booking.idempotency.enabled:true}") boolean idempotencyEnabled
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                Clock.systemUTC(),
                transactionOperationsProvider.getIfAvailable(TransactionOperations::withoutTransaction),
                bookedSeatCacheProvider.getIfAvailable(() -> BookedSeatCachePort.NO_OP),
                seatHoldPortProvider.getIfAvailable(() -> SeatHoldPort.NO_OP),
                eventPublisherProvider.getIfAvailable(() -> NO_OP_EVENT_PUBLISHER),
                idempotencyRepositoryProvider.getIfAvailable(),
                idempotencyEnabled
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                clock,
                TransactionOperations.withoutTransaction(),
                BookedSeatCachePort.NO_OP,
                SeatHoldPort.NO_OP,
                NO_OP_EVENT_PUBLISHER,
                null,
                true
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                clock,
                transactionOperations,
                BookedSeatCachePort.NO_OP,
                SeatHoldPort.NO_OP,
                NO_OP_EVENT_PUBLISHER,
                null,
                true
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations,
            ApplicationEventPublisher eventPublisher
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                clock,
                transactionOperations,
                BookedSeatCachePort.NO_OP,
                SeatHoldPort.NO_OP,
                eventPublisher,
                null,
                true
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations,
            BookedSeatCachePort bookedSeatCache
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                clock,
                transactionOperations,
                bookedSeatCache,
                SeatHoldPort.NO_OP,
                NO_OP_EVENT_PUBLISHER,
                null,
                true
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations,
            ApplicationEventPublisher eventPublisher,
            BookingIdempotencyRepository idempotencyRepository,
            boolean idempotencyEnabled
    ) {
        this(
                bookingRepository,
                showtimeModuleApi,
                clock,
                transactionOperations,
                BookedSeatCachePort.NO_OP,
                SeatHoldPort.NO_OP,
                eventPublisher,
                idempotencyRepository,
                idempotencyEnabled
        );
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
        this(
                bookingRepository,
                showtimeModuleApi,
                clock,
                transactionOperations,
                bookedSeatCache,
                seatHoldPort,
                eventPublisher,
                null,
                true
        );
    }

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeModuleApi showtimeModuleApi,
            Clock clock,
            TransactionOperations transactionOperations,
            BookedSeatCachePort bookedSeatCache,
            SeatHoldPort seatHoldPort,
            ApplicationEventPublisher eventPublisher,
            BookingIdempotencyRepository idempotencyRepository,
            boolean idempotencyEnabled
    ) {
        this.bookingRepository = bookingRepository;
        this.showtimeModuleApi = showtimeModuleApi;
        this.clock = clock;
        this.transactionOperations = transactionOperations != null
                ? transactionOperations
                : TransactionOperations.withoutTransaction();
        this.bookedSeatCache = bookedSeatCache != null ? bookedSeatCache : BookedSeatCachePort.NO_OP;
        this.seatHoldPort = seatHoldPort != null ? seatHoldPort : SeatHoldPort.NO_OP;
        this.eventPublisher = eventPublisher != null ? eventPublisher : NO_OP_EVENT_PUBLISHER;
        this.idempotencyRepository = idempotencyRepository;
        this.idempotencyEnabled = idempotencyEnabled;
    }

    public Booking createBooking(UUID userId, UUID showtimeId, List<UUID> seatIds) {
        return createBooking(userId, showtimeId, seatIds, null);
    }

    public Booking createBooking(UUID userId, UUID showtimeId, List<UUID> seatIds, String idempotencyKey) {
        validateBookingRequest(userId, showtimeId, seatIds);
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        List<UUID> sortedSeatIds = seatIds.stream().sorted().toList();
        String requestHash = normalizedKey != null
                ? computeRequestHash(userId, showtimeId, sortedSeatIds)
                : null;

        SeatHoldPort.BookingAcquisition acquisition = seatHoldPort.acquireForBooking(showtimeId, sortedSeatIds, userId);
        boolean acquiredHold = !acquisition.isConflict();
        if (!acquiredHold && normalizedKey == null) {
            throw new SeatAlreadyBookedException("Seat has already been booked");
        }

        try {
            List<SeatSnapshot> sortedSeats = validateAndSortSeatSnapshots(
                    showtimeModuleApi.getSeatSnapshots(sortedSeatIds),
                    sortedSeatIds
            );

            boolean[] newlyCreated = {false};
            Booking saved = transactionOperations.execute(status -> {
                if (normalizedKey != null) {
                    Instant now = clock.instant();
                    boolean claimed = idempotencyRepository.tryClaim(
                            userId,
                            normalizedKey,
                            requestHash,
                            CREATED_STATUS,
                            now,
                            now.plus(IDEMPOTENCY_TTL)
                    );
                    if (!claimed) {
                        return replayIdempotentBooking(userId, normalizedKey, requestHash);
                    }
                }

                ShowtimeMetadata showtime = showtimeModuleApi.lockShowtimeMetadataForBooking(showtimeId);
                validateShowtime(showtime, showtimeId);
                validateSeatAuditoriums(showtime, sortedSeats);
                validateSeatAvailable(sortedSeatIds, showtimeId);

                List<bookingSeat> bookingSeats = createBookingSeats(showtime, sortedSeats);
                BigDecimal totalAmount = getTotalAmount(bookingSeats);

                Booking booking = new Booking(userId, showtimeId, bookingSeats, totalAmount);
                Booking persisted = bookingRepository.save(booking);
                if (normalizedKey != null) {
                    idempotencyRepository.complete(userId, normalizedKey, persisted.getBookingId(), CREATED_STATUS);
                }
                eventPublisher.publishEvent(new BookingCreatedEvent(
                        persisted.getBookingId(),
                        persisted.getShowtimeId(),
                        persisted.getUserId(),
                        sortedSeatIds,
                        clock.instant()
                ));
                newlyCreated[0] = true;
                return persisted;
            });

            if (newlyCreated[0]) {
                seatHoldPort.markSeatsBooked(showtimeId, sortedSeatIds);
            } else if (acquiredHold) {
                seatHoldPort.releaseBookingLock(showtimeId, acquisition, true);
            }
            return saved;
        } catch (RuntimeException ex) {
            if (acquiredHold) {
                boolean restorePreviousHolds = !(ex instanceof SeatAlreadyBookedException);
                seatHoldPort.releaseBookingLock(showtimeId, acquisition, restorePreviousHolds);
            }
            throw ex;
        }
    }

    private String normalizeIdempotencyKey(String idempotencyKey) {
        if (!idempotencyEnabled || idempotencyRepository == null || idempotencyKey == null) {
            return null;
        }
        String trimmed = idempotencyKey.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "Idempotency-Key must not exceed " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters");
        }
        return trimmed;
    }

    private Booking replayIdempotentBooking(UUID userId, String idempotencyKey, String requestHash) {
        BookingIdempotencyRecord existing = idempotencyRepository.find(userId, idempotencyKey)
                .orElseThrow(() -> new IdempotencyConflictException(
                        "Concurrent request with the same Idempotency-Key is already in progress"));
        if (!requestHash.equals(existing.requestHash())) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key was already used with a different request payload");
        }
        if (existing.bookingId() == null) {
            throw new IdempotencyConflictException(
                    "Request with the same Idempotency-Key is still being processed");
        }
        return bookingRepository.findByIdAndUserId(existing.bookingId(), userId)
                .orElseThrow(() -> new BookingNotFoundException(existing.bookingId()));
    }

    private static String computeRequestHash(UUID userId, UUID showtimeId, List<UUID> sortedSeatIds) {
        String payload = userId + ":" + showtimeId + ":" + sortedSeatIds.stream()
                .map(UUID::toString)
                .collect(Collectors.joining(","));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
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
        cancelBooking(userId, bookingId, false);
    }

    @Transactional
    public void cancelBooking(UUID userId, UUID bookingId, boolean isAdmin) {
        if (bookingId == null || (!isAdmin && userId == null)) {
            throw new IllegalArgumentException("userId and bookingId must not be null");
        }
        Booking booking = (isAdmin
                ? bookingRepository.findByIdForUpdate(bookingId)
                : bookingRepository.findByIdAndUserIdForUpdate(bookingId, userId))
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
        eventPublisher.publishEvent(new BookingCancelledEvent(
                booking.getBookingId(),
                booking.getShowtimeId(),
                booking.getUserId(),
                releasedSeatIds,
                now
        ));
    }

    public List<Booking> getBookingsByUserId(UUID userId) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        return bookingRepository.findAllByUserId(userId);
    }

    @Transactional(readOnly = true)
    public BookingPage getBookingSummariesByUserId(UUID userId, int page, int pageSize) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        validatePagination(page, pageSize);
        return bookingRepository.findSummariesByUserId(userId, page, pageSize);
    }

    @Transactional(readOnly = true)
    public BookingPage getAdminBookingSummaries(
            BookingStatus status,
            UUID userId,
            UUID showtimeId,
            int page,
            int pageSize
    ) {
        validatePagination(page, pageSize);
        return bookingRepository.findSummariesForAdmin(status, userId, showtimeId, page, pageSize);
    }

    private void validatePagination(int page, int pageSize) {
        if (page < 1) {
            throw new IllegalArgumentException("page must be at least 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be between 1 and " + MAX_PAGE_SIZE);
        }
    }

    public Booking getBookingByUserId(UUID userId, UUID bookingId) {
        return getBooking(userId, bookingId, false);
    }

    @Transactional(readOnly = true)
    public Booking getBooking(UUID userId, UUID bookingId, boolean isAdmin) {
        if (bookingId == null || (!isAdmin && userId == null)) {
            throw new IllegalArgumentException("userId and bookingId must not be null");
        }
        return (isAdmin
                ? bookingRepository.findById(bookingId)
                : bookingRepository.findByIdAndUserId(bookingId, userId))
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

    public long currentBookedSeatsVersion(UUID showtimeId) {
        return bookedSeatCache.currentVersion(showtimeId);
    }

    public VersionedSeatAvailability getVersionedSeatAvailability(UUID showtimeId) {
        List<SeatSnapshot> seats = showtimeModuleApi.findShowtimeSeats(showtimeId)
                .orElseThrow(() -> new ShowtimeNotFoundException(showtimeId));
        BookedSeatCachePort.VersionedBookedSeats bookedSeats = bookedSeatCache.getOrLoadVersioned(
                showtimeId,
                () -> bookingRepository.findBookedSeatIdSet(showtimeId));
        return new VersionedSeatAvailability(seats, bookedSeats.bookedSeatIds(), bookedSeats.version());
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
