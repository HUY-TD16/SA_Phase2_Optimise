package com.example.cinema.modules.booking.business;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface BookingIdempotencyRepository {

    boolean tryClaim(
            UUID userId,
            String idempotencyKey,
            String requestHash,
            int responseStatus,
            Instant createdAt,
            Instant expiresAt
    );

    Optional<BookingIdempotencyRecord> find(UUID userId, String idempotencyKey);

    void complete(UUID userId, String idempotencyKey, UUID bookingId, int responseStatus);
}
