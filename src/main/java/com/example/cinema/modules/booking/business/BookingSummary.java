package com.example.cinema.modules.booking.business;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record BookingSummary(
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
    public static BookingSummary from(Booking booking) {
        return new BookingSummary(
                booking.getBookingId(),
                booking.getBookingCode(),
                booking.getUserId(),
                booking.getShowtimeId(),
                booking.getStatus(),
                booking.getTotalAmount(),
                booking.getPaymentStatus(),
                booking.getCreatedAt(),
                booking.getCancelledAt()
        );
    }
}
