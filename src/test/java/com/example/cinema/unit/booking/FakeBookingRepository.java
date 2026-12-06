package com.example.cinema.unit.booking;

import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingPage;
import com.example.cinema.modules.booking.business.BookingRepository;
import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import com.example.cinema.modules.booking.business.SeatAlreadyBookedException;
import com.example.cinema.modules.booking.business.bookingSeat;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class FakeBookingRepository implements BookingRepository {

    private final Map<UUID, Booking> bookingsById = new HashMap<>();
    private final Map<SeatKey, UUID> activeBookingBySeat = new HashMap<>();
    private int batchBookedSeatLookupCount;
    private int singleSeatExistsLookupCount;
    private List<UUID> lastBatchBookedSeatLookupIds = List.of();

    @Override
    public Booking save(Booking booking) {
        if (booking.getStatus() == BookingStatus.CONFIRMED) {
            for (bookingSeat seat : booking.getSeats()) {
                if (seat.getReleasedAt() == null) {
                    SeatKey key = new SeatKey(booking.getShowtimeId(), seat.getSeatId());
                    UUID existingOwner = activeBookingBySeat.get(key);
                    if (existingOwner != null && !existingOwner.equals(booking.getBookingId())) {
                        throw new SeatAlreadyBookedException("Seat has already been booked");
                    }
                }
            }
        }

        Booking previousBooking = bookingsById.put(booking.getBookingId(), booking);
        if (previousBooking != null) {
            removeActiveSeats(previousBooking);
        }

        if (booking.getStatus() == BookingStatus.CONFIRMED) {
            for (bookingSeat seat : booking.getSeats()) {
                if (seat.getReleasedAt() == null) {
                    activeBookingBySeat.put(
                            new SeatKey(booking.getShowtimeId(), seat.getSeatId()),
                            booking.getBookingId()
                    );
                }
            }
        }
        return booking;
    }

    @Override
    public Optional<Booking> findById(UUID bookingId) {
        return Optional.ofNullable(bookingsById.get(bookingId));
    }

    @Override
    public Optional<Booking> findByIdForUpdate(UUID bookingId) {
        return findById(bookingId);
    }

    @Override
    public Optional<Booking> findByIdAndUserId(UUID bookingId, UUID userId) {
        return findById(bookingId).filter(booking -> booking.getUserId().equals(userId));
    }

    @Override
    public Optional<Booking> findByIdAndUserIdForUpdate(UUID bookingId, UUID userId) {
        return findByIdAndUserId(bookingId, userId);
    }

    @Override
    public java.util.List<Booking> findAllByUserId(UUID userId) {
        return bookingsById.values().stream()
                .filter(booking -> booking.getUserId().equals(userId))
                .toList();
    }

    @Override
    public BookingPage findSummariesByUserId(UUID userId, int page, int pageSize) {
        return findSummariesForAdmin(null, userId, null, page, pageSize);
    }

    @Override
    public BookingPage findSummariesForAdmin(
            BookingStatus status,
            UUID userId,
            UUID showtimeId,
            int page,
            int pageSize
    ) {
        List<BookingSummary> all = bookingsById.values().stream()
                .filter(booking -> status == null || booking.getStatus() == status)
                .filter(booking -> userId == null || booking.getUserId().equals(userId))
                .filter(booking -> showtimeId == null || booking.getShowtimeId().equals(showtimeId))
                .sorted(Comparator.comparing(Booking::getCreatedAt, Comparator.reverseOrder())
                        .thenComparing(Booking::getBookingId, Comparator.reverseOrder()))
                .map(BookingSummary::from)
                .toList();
        int totalItems = all.size();
        int totalPages = totalItems == 0 ? 0 : (int) Math.ceil((double) totalItems / pageSize);
        int fromIndex = Math.min((page - 1) * pageSize, totalItems);
        int toIndex = Math.min(fromIndex + pageSize, totalItems);
        return new BookingPage(all.subList(fromIndex, toIndex), page, pageSize, totalItems, totalPages);
    }

    @Override
    public boolean existsByShowtimeIdAndSeatId(UUID showtimeId, UUID seatId) {
        singleSeatExistsLookupCount++;
        return activeBookingBySeat.containsKey(new SeatKey(showtimeId, seatId));
    }

    @Override
    public Booking cancel(Booking booking, java.time.Instant cancelledAt) {
        return save(booking.cancel(cancelledAt));
    }

    @Override
    public void deleteById(UUID bookingId) {
        Booking booking = bookingsById.remove(bookingId);
        if (booking != null) {
            removeActiveSeats(booking);
        }
    }

    @Override
    public boolean existsConfirmedByShowtimeId(UUID showtimeId) {
        return bookingsById.values().stream()
                .anyMatch(booking -> booking.getShowtimeId().equals(showtimeId)
                        && booking.getStatus() == BookingStatus.CONFIRMED);
    }

    @Override
    public List<UUID> findBookedSeatIds(UUID showtimeId) {
        return activeBookingBySeat.keySet().stream().filter(key -> key.showtimeId.equals(showtimeId))
                .map(key -> key.seatId).toList();
    }

    @Override
    public List<UUID> findBookedSeatIds(UUID showtimeId, Collection<UUID> seatIds) {
        batchBookedSeatLookupCount++;
        lastBatchBookedSeatLookupIds = seatIds == null ? List.of() : List.copyOf(seatIds);
        if (seatIds == null || seatIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> targets = new HashSet<>(seatIds);
        return activeBookingBySeat.keySet().stream()
                .filter(key -> key.showtimeId.equals(showtimeId) && targets.contains(key.seatId))
                .map(key -> key.seatId)
                .toList();
    }

    List<UUID> getLastBatchBookedSeatLookupIds() {
        return lastBatchBookedSeatLookupIds;
    }

    int getBookingCount() {
        return bookingsById.size();
    }

    int getBatchBookedSeatLookupCount() {
        return batchBookedSeatLookupCount;
    }

    int getSingleSeatExistsLookupCount() {
        return singleSeatExistsLookupCount;
    }

    private void removeActiveSeats(Booking booking) {
        for (bookingSeat seat : booking.getSeats()) {
            activeBookingBySeat.remove(new SeatKey(booking.getShowtimeId(), seat.getSeatId()));
        }
    }

    private static final class SeatKey {
        private final UUID showtimeId;
        private final UUID seatId;

        private SeatKey(UUID showtimeId, UUID seatId) {
            this.showtimeId = showtimeId;
            this.seatId = seatId;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof SeatKey)) {
                return false;
            }
            SeatKey that = (SeatKey) other;
            return Objects.equals(showtimeId, that.showtimeId)
                    && Objects.equals(seatId, that.seatId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(showtimeId, seatId);
        }
    }
}
