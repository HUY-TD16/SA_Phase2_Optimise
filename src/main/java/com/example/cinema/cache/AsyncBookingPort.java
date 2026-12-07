package com.example.cinema.cache;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain-facing port for asynchronous spike-load booking intake backed by Redis Streams.
 */
public interface AsyncBookingPort {

    AsyncBookingPort NO_OP = new AsyncBookingPort() {
        @Override
        public EnqueueResult enqueueBooking(UUID userId, UUID showtimeId, List<UUID> seatIds) {
            return EnqueueResult.unavailable();
        }

        @Override
        public Optional<AsyncBookingTicket> findStatus(UUID requestId, UUID userId) {
            return Optional.empty();
        }
    };

    EnqueueResult enqueueBooking(UUID userId, UUID showtimeId, List<UUID> seatIds);

    Optional<AsyncBookingTicket> findStatus(UUID requestId, UUID userId);

    enum EnqueueStatus {
        QUEUED,
        UNAVAILABLE
    }

    enum TicketState {
        QUEUED,
        COMPLETED,
        FAILED
    }

    record EnqueueResult(
            EnqueueStatus status,
            UUID requestId,
            String streamRecordId,
            Instant queuedAt
    ) {
        public static EnqueueResult queued(UUID requestId, String streamRecordId, Instant queuedAt) {
            return new EnqueueResult(EnqueueStatus.QUEUED, requestId, streamRecordId, queuedAt);
        }

        public static EnqueueResult unavailable() {
            return new EnqueueResult(EnqueueStatus.UNAVAILABLE, null, null, null);
        }
    }

    record AsyncBookingTicket(
            UUID requestId,
            UUID userId,
            UUID showtimeId,
            List<UUID> seatIds,
            TicketState state,
            UUID bookingId,
            String bookingCode,
            BigDecimal totalAmount,
            String errorCode,
            String errorMessage,
            Instant updatedAt
    ) {
        public AsyncBookingTicket {
            seatIds = seatIds == null ? List.of() : List.copyOf(seatIds);
        }
    }
}
