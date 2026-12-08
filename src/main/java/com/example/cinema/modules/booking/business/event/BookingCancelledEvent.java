package com.example.cinema.modules.booking.business.event;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record BookingCancelledEvent(
        UUID bookingId,
        UUID showtimeId,
        UUID userId,
        List<UUID> releasedSeatIds,
        Instant occurredAt
) {
    public BookingCancelledEvent {
        releasedSeatIds = releasedSeatIds == null ? List.of() : List.copyOf(releasedSeatIds);
    }
}
