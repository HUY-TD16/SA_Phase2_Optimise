package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface BookingJpaRepository extends JpaRepository<BookingEntity, UUID>, BookingSummaryQuery {
    boolean existsByShowtimeId(UUID showtimeId);
    boolean existsByShowtimeIdAndStatus(UUID showtimeId, BookingStatus status);
    Optional<BookingEntity> findByIdAndUserId(UUID bookingId, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BookingEntity b where b.id = :bookingId")
    Optional<BookingEntity> findByIdForUpdate(UUID bookingId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BookingEntity b where b.id = :bookingId and b.userId = :userId")
    Optional<BookingEntity> findByIdAndUserIdForUpdate(UUID bookingId, UUID userId);

    List<BookingEntity> findAllByUserIdOrderByCreatedAtDesc(UUID userId);

    @Query(
            value = """
                    select new com.example.cinema.modules.booking.business.BookingSummary(
                        b.id,
                        b.bookingCode,
                        b.userId,
                        b.showtimeId,
                        b.status,
                        b.totalAmount,
                        b.paymentStatus,
                        b.createdAt,
                        b.cancelledAt
                    )
                    from BookingEntity b
                    where b.userId = :userId
                    order by b.createdAt desc, b.id desc
                    """,
            countQuery = "select count(b) from BookingEntity b where b.userId = :userId"
    )
    Page<BookingSummary> findSummariesByUserId(UUID userId, Pageable pageable);
}

