package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.business.BookingPage;
import java.util.List;

public record BookingPageResponse(
        List<BookingSummaryResponse> data,
        Pagination pagination,
        Meta meta
) {
    public record Pagination(int page, int size, long totalElements, int totalPages) {}

    public record Meta(int page, int pageSize, long totalItems, int totalPages) {}

    public static BookingPageResponse from(BookingPage page) {
        List<BookingSummaryResponse> items = page.items().stream()
                .map(BookingSummaryResponse::from)
                .toList();
        return new BookingPageResponse(
                items,
                new Pagination(page.page(), page.pageSize(), page.totalItems(), page.totalPages()),
                new Meta(page.page(), page.pageSize(), page.totalItems(), page.totalPages())
        );
    }

    static int resolvePageSize(Integer pageSize, Integer size, int defaultPageSize) {
        if (pageSize != null) {
            return pageSize;
        }
        return size != null ? size : defaultPageSize;
    }
}
