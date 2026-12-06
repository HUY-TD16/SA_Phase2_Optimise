package com.example.cinema.modules.booking.business.event;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record BookingCreatedEvent(
        UUID bookingId,
        UUID showtimeId,
        UUID userId,
        List<UUID> seatIds,
        Instant occurredAt
) {
    public BookingCreatedEvent {
        seatIds = seatIds == null ? List.of() : List.copyOf(seatIds);
    }
}
