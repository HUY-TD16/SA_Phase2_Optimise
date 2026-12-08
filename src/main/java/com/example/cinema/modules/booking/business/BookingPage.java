package com.example.cinema.modules.booking.business;

import java.util.List;

public record BookingPage(
        List<BookingSummary> items,
        int page,
        int pageSize,
        long totalItems,
        int totalPages
) {
    public BookingPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
