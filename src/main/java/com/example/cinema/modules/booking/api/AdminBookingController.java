package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.BookingStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/bookings")
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class AdminBookingController {

    private final BookingService bookingService;

    public AdminBookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @GetMapping
    public ResponseEntity<List<BookingSummaryResponse>> listAll(
            @RequestParam(name = "status", required = false) BookingStatus status,
            @RequestParam(name = "userId", required = false) UUID userId,
            @RequestParam(name = "showtimeId", required = false) UUID showtimeId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", required = false) Integer pageSize,
            @RequestParam(name = "size", required = false) Integer size
    ) {
        int resolvedPageSize = pageSize != null
                ? pageSize
                : (size != null ? size : BookingService.DEFAULT_PAGE_SIZE);
        List<BookingSummaryResponse> response = bookingService
                .getAdminBookingSummaries(status, userId, showtimeId, page, resolvedPageSize)
                .items()
                .stream()
                .map(BookingSummaryResponse::from)
                .toList();
        return ResponseEntity.ok(response);
    }
}
