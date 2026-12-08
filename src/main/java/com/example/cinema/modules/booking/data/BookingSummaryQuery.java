package com.example.cinema.modules.booking.data;

import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

interface BookingSummaryQuery {
    Page<BookingSummary> findAdminSummaries(
            BookingStatus status,
            UUID userId,
            UUID showtimeId,
            Pageable pageable
    );
}
