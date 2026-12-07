package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.BookingIdempotencyRecord;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface BookingIdempotencyKeyJpaRepository
        extends JpaRepository<BookingIdempotencyKeyEntity, BookingIdempotencyKeyEntity.KeyId> {

    @Modifying
    @Query(
            value = """
                    INSERT INTO booking_idempotency_keys (
                        user_id, idempotency_key, request_hash, booking_id, response_status, created_at, expires_at
                    )
                    VALUES (
                        :userId, :idempotencyKey, :requestHash, NULL, :responseStatus, :createdAt, :expiresAt
                    )
                    ON CONFLICT (user_id, idempotency_key) DO UPDATE
                        SET request_hash = EXCLUDED.request_hash,
                            booking_id = NULL,
                            response_status = EXCLUDED.response_status,
                            created_at = EXCLUDED.created_at,
                            expires_at = EXCLUDED.expires_at
                        WHERE booking_idempotency_keys.expires_at <= :createdAt
                    """,
            nativeQuery = true
    )
    int claimIfAbsentOrExpired(
            @Param("userId") UUID userId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash,
            @Param("responseStatus") int responseStatus,
            @Param("createdAt") Instant createdAt,
            @Param("expiresAt") Instant expiresAt
    );

    @Query("""
            select new com.example.cinema.modules.booking.business.BookingIdempotencyRecord(
                k.requestHash,
                k.bookingId,
                k.responseStatus
            )
            from BookingIdempotencyKeyEntity k
            where k.userId = :userId and k.idempotencyKey = :idempotencyKey
            """)
    Optional<BookingIdempotencyRecord> findRecord(
            @Param("userId") UUID userId,
            @Param("idempotencyKey") String idempotencyKey
    );

    @Modifying
    @Query("""
            update BookingIdempotencyKeyEntity k
            set k.bookingId = :bookingId,
                k.responseStatus = :responseStatus
            where k.userId = :userId and k.idempotencyKey = :idempotencyKey
            """)
    int completeBooking(
            @Param("userId") UUID userId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("bookingId") UUID bookingId,
            @Param("responseStatus") int responseStatus
    );
}
