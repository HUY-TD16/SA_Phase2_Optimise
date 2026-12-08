package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.BookingIdempotencyRecord;
import com.example.cinema.modules.booking.business.BookingIdempotencyRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
class BookingIdempotencyRepositoryAdapter implements BookingIdempotencyRepository {

    private final BookingIdempotencyKeyJpaRepository jpaRepository;

    @Autowired
    BookingIdempotencyRepositoryAdapter(ObjectProvider<BookingIdempotencyKeyJpaRepository> jpaRepositoryProvider) {
        this(jpaRepositoryProvider.getIfAvailable());
    }

    BookingIdempotencyRepositoryAdapter(BookingIdempotencyKeyJpaRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public boolean tryClaim(
            UUID userId,
            String idempotencyKey,
            String requestHash,
            int responseStatus,
            Instant createdAt,
            Instant expiresAt
    ) {
        return jpaRepository.claimIfAbsentOrExpired(
                userId,
                idempotencyKey,
                requestHash,
                responseStatus,
                createdAt,
                expiresAt
        ) == 1;
    }

    @Override
    public Optional<BookingIdempotencyRecord> find(UUID userId, String idempotencyKey) {
        return jpaRepository.findRecord(userId, idempotencyKey);
    }

    @Override
    public void complete(UUID userId, String idempotencyKey, UUID bookingId, int responseStatus) {
        jpaRepository.completeBooking(userId, idempotencyKey, bookingId, responseStatus);
    }
}
