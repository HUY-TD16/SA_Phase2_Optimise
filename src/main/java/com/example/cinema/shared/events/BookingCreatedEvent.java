package com.example.cinema.shared.events;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record BookingCreatedEvent(UUID bookingId, UUID showtimeId, List<UUID> seatIds) {

    public BookingCreatedEvent(UUID bookingId, UUID showtimeId, Collection<UUID> seatIds) {
        this(
                Objects.requireNonNull(bookingId, "bookingId must not be null"),
                Objects.requireNonNull(showtimeId, "showtimeId must not be null"),
                List.copyOf(Objects.requireNonNull(seatIds, "seatIds must not be null"))
        );
    }
}
