package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.BookingIdempotencyRecord;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BookingIdempotencyRepositoryAdapterTest {

    @Test
    void tryClaimReturnsTrueOnlyWhenUpsertAffectsOneRow() {
        BookingIdempotencyKeyJpaRepository jpaRepository = mock(BookingIdempotencyKeyJpaRepository.class);
        BookingIdempotencyRepositoryAdapter adapter = new BookingIdempotencyRepositoryAdapter(jpaRepository);

        UUID userId = UUID.randomUUID();
        String key = "idem-001";
        String hash = "a".repeat(64);
        Instant now = Instant.parse("2026-12-07T14:00:00Z");
        Instant expiresAt = now.plusSeconds(86_400);

        when(jpaRepository.claimIfAbsentOrExpired(userId, key, hash, 201, now, expiresAt))
                .thenReturn(1)
                .thenReturn(0);

        assertTrue(adapter.tryClaim(userId, key, hash, 201, now, expiresAt));
        assertFalse(adapter.tryClaim(userId, key, hash, 201, now, expiresAt));
    }

    @Test
    void findAndCompleteDelegateDirectlyToProjectionAndUpdate() {
        BookingIdempotencyKeyJpaRepository jpaRepository = mock(BookingIdempotencyKeyJpaRepository.class);
        BookingIdempotencyRepositoryAdapter adapter = new BookingIdempotencyRepositoryAdapter(jpaRepository);

        UUID userId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        String key = "idem-002";
        BookingIdempotencyRecord expected = new BookingIdempotencyRecord("b".repeat(64), bookingId, 201);

        when(jpaRepository.findRecord(userId, key)).thenReturn(Optional.of(expected));

        assertEquals(Optional.of(expected), adapter.find(userId, key));
        adapter.complete(userId, key, bookingId, 201);

        verify(jpaRepository).findRecord(userId, key);
        verify(jpaRepository).completeBooking(userId, key, bookingId, 201);
    }
}
