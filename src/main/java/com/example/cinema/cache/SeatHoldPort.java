package com.example.cinema.cache;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Domain-facing port for atomic distributed seat holds (Redis SETNX with TTL)
 * and fast pre-booking contention gating without coupling business modules to Redis.
 */
public interface SeatHoldPort {

    SeatHoldPort NO_OP = new SeatHoldPort() {
        @Override
        public HoldResult holdSeats(UUID showtimeId, List<UUID> seatIds, UUID userId) {
            return HoldResult.unavailable();
        }

        @Override
        public int releaseSeats(UUID showtimeId, Collection<UUID> seatIds, UUID userId) {
            return 0;
        }

        @Override
        public List<SeatHoldState> getHolds(UUID showtimeId, Collection<UUID> seatIds) {
            return List.of();
        }

        @Override
        public BookingAcquisition acquireForBooking(UUID showtimeId, List<UUID> seatIds, UUID userId) {
            return BookingAcquisition.bypassed();
        }

        @Override
        public void releaseBookingLock(UUID showtimeId, BookingAcquisition acquisition, boolean restorePreviousHolds) {
            // No-op when Redis seat hold is disabled.
        }

        @Override
        public void markSeatsBooked(UUID showtimeId, Collection<UUID> seatIds) {
            // No-op when Redis seat hold is disabled.
        }

        @Override
        public void releaseBookedGuards(UUID showtimeId, Collection<UUID> seatIds) {
            // No-op when Redis seat hold is disabled.
        }
    };

    HoldResult holdSeats(UUID showtimeId, List<UUID> seatIds, UUID userId);

    int releaseSeats(UUID showtimeId, Collection<UUID> seatIds, UUID userId);

    List<SeatHoldState> getHolds(UUID showtimeId, Collection<UUID> seatIds);

    BookingAcquisition acquireForBooking(UUID showtimeId, List<UUID> seatIds, UUID userId);

    void releaseBookingLock(UUID showtimeId, BookingAcquisition acquisition, boolean restorePreviousHolds);

    void markSeatsBooked(UUID showtimeId, Collection<UUID> seatIds);

    void releaseBookedGuards(UUID showtimeId, Collection<UUID> seatIds);

    enum HoldStatus {
        ACQUIRED,
        CONFLICT,
        UNAVAILABLE
    }

    record HoldResult(
            HoldStatus status,
            List<UUID> seatIds,
            UUID conflictedSeatId,
            long ttlSeconds,
            Instant expiresAt
    ) {
        public HoldResult {
            seatIds = seatIds == null ? List.of() : List.copyOf(seatIds);
        }

        public static HoldResult acquired(List<UUID> seatIds, long ttlSeconds, Instant expiresAt) {
            return new HoldResult(HoldStatus.ACQUIRED, seatIds, null, ttlSeconds, expiresAt);
        }

        public static HoldResult conflict(UUID conflictedSeatId) {
            return new HoldResult(HoldStatus.CONFLICT, List.of(), conflictedSeatId, 0L, null);
        }

        public static HoldResult unavailable() {
            return new HoldResult(HoldStatus.UNAVAILABLE, List.of(), null, 0L, null);
        }
    }

    record SeatHoldState(
            UUID seatId,
            UUID holderUserId,
            boolean bookedGuard,
            long ttlSeconds
    ) {
    }

    enum AcquisitionStatus {
        ACQUIRED,
        CONFLICT,
        BYPASSED
    }

    record BookingAcquisition(
            AcquisitionStatus status,
            String lockToken,
            UUID userId,
            List<UUID> newlyLockedSeatIds,
            List<UUID> previouslyHeldSeatIds,
            UUID conflictedSeatId
    ) {
        public BookingAcquisition {
            newlyLockedSeatIds = newlyLockedSeatIds == null ? List.of() : List.copyOf(newlyLockedSeatIds);
            previouslyHeldSeatIds = previouslyHeldSeatIds == null ? List.of() : List.copyOf(previouslyHeldSeatIds);
        }

        public static BookingAcquisition acquired(
                String lockToken,
                UUID userId,
                List<UUID> newlyLockedSeatIds,
                List<UUID> previouslyHeldSeatIds
        ) {
            return new BookingAcquisition(
                    AcquisitionStatus.ACQUIRED,
                    lockToken,
                    userId,
                    newlyLockedSeatIds,
                    previouslyHeldSeatIds,
                    null
            );
        }

        public static BookingAcquisition conflict(UUID conflictedSeatId) {
            return new BookingAcquisition(
                    AcquisitionStatus.CONFLICT,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    conflictedSeatId
            );
        }

        public static BookingAcquisition bypassed() {
            return new BookingAcquisition(
                    AcquisitionStatus.BYPASSED,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    null
            );
        }

        public boolean isConflict() {
            return status == AcquisitionStatus.CONFLICT;
        }

        public boolean isAcquired() {
            return status == AcquisitionStatus.ACQUIRED;
        }
    }
}
