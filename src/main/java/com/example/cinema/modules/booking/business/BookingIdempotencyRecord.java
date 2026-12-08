package com.example.cinema.modules.booking.business;

import java.util.UUID;

public record BookingIdempotencyRecord(
        String requestHash,
        UUID bookingId,
        int responseStatus
) {
}
