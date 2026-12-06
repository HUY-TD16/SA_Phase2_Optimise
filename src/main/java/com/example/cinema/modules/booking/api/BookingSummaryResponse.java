package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import com.example.cinema.modules.booking.business.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public class BookingSummaryResponse {

    private final UUID bookingId;
    private final String bookingCode;
    private final UUID userId;
    private final UUID showtimeId;
    private final BookingStatus status;
    private final BigDecimal totalAmount;
    private final PaymentStatus paymentStatus;
    private final Instant createdAt;
    private final Instant cancelledAt;

    public BookingSummaryResponse(
            UUID bookingId,
            String bookingCode,
            UUID userId,
            UUID showtimeId,
            BookingStatus status,
            BigDecimal totalAmount,
            PaymentStatus paymentStatus,
            Instant createdAt,
            Instant cancelledAt
    ) {
        this.bookingId = bookingId;
        this.bookingCode = bookingCode;
        this.userId = userId;
        this.showtimeId = showtimeId;
        this.status = status;
        this.totalAmount = totalAmount;
        this.paymentStatus = paymentStatus;
        this.createdAt = createdAt;
        this.cancelledAt = cancelledAt;
    }

    public static BookingSummaryResponse from(BookingSummary summary) {
        return new BookingSummaryResponse(
                summary.bookingId(),
                summary.bookingCode(),
                summary.userId(),
                summary.showtimeId(),
                summary.status(),
                summary.totalAmount(),
                summary.paymentStatus(),
                summary.createdAt(),
                summary.cancelledAt()
        );
    }

    public UUID getId() { return bookingId; }
    public UUID getBookingId() { return bookingId; }
    public String getBookingCode() { return bookingCode; }
    public UUID getUserId() { return userId; }
    public UUID getShowtimeId() { return showtimeId; }
    public BookingStatus getStatus() { return status; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public PaymentStatus getPaymentStatus() { return paymentStatus; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getCancelledAt() { return cancelledAt; }
}
