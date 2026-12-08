package com.example.cinema.modules.booking.business;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface BookingRepository {
    Booking save(Booking booking);
    Optional<Booking> findById(UUID bookingId);
    Optional<Booking> findByIdForUpdate(UUID bookingId);
    Optional<Booking> findByIdAndUserId(UUID bookingId, UUID userId);
    Optional<Booking> findByIdAndUserIdForUpdate(UUID bookingId, UUID userId);
    List<Booking> findAllByUserId(UUID userId);
    BookingPage findSummariesByUserId(UUID userId, int page, int pageSize);
    BookingPage findSummariesForAdmin(BookingStatus status, UUID userId, UUID showtimeId, int page, int pageSize);
    boolean existsByShowtimeIdAndSeatId(UUID showtimeId, UUID seatId);
    boolean existsConfirmedByShowtimeId(UUID showtimeId);
    List<UUID> findBookedSeatIds(UUID showtimeId);
    default Set<UUID> findBookedSeatIdSet(UUID showtimeId) {
        return new HashSet<>(findBookedSeatIds(showtimeId));
    }
    List<UUID> findBookedSeatIds(UUID showtimeId, Collection<UUID> seatIds);
    Booking cancel(Booking booking, Instant cancelledAt);
    void deleteById(UUID bookingId);
}
