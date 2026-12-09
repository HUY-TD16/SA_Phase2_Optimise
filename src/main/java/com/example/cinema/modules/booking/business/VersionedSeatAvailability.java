package com.example.cinema.modules.booking.business;

import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Versioned seat map projection combining static auditorium layout with Redis-tracked
 * booked seat version so HTTP read controllers can safely cache pre-serialized payloads.
 */
public record VersionedSeatAvailability(
        List<SeatSnapshot> seats,
        Set<UUID> bookedSeatIds,
        long version
) {

    public VersionedSeatAvailability {
        seats = seats == null ? List.of() : seats;
        bookedSeatIds = bookedSeatIds == null ? Set.of() : bookedSeatIds;
    }
}
