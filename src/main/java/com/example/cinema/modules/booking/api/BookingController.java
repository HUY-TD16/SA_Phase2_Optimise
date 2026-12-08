package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.business.BookingService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/bookings")
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class BookingController {

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    public ResponseEntity<BookingResponseEnvelope<BookingDetailResponse>> create(
            @RequestBody CreateBookingRequest request,
            @AuthenticationPrincipal UUID userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        BookingDetailResponse detail = BookingDetailResponse.from(
                bookingService.createBooking(userId, request.getShowtimeId(), request.getSeatIds(), idempotencyKey));
        return ResponseEntity.status(HttpStatus.CREATED).body(BookingResponseEnvelope.of(detail));
    }

    @GetMapping({"", "/me"})
    public ResponseEntity<BookingPageResponse> getAllByUserId(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", required = false) Integer pageSize,
            @RequestParam(name = "size", required = false) Integer size
    ) {
        int resolvedPageSize = BookingPageResponse.resolvePageSize(pageSize, size, BookingService.DEFAULT_PAGE_SIZE);
        return ResponseEntity.ok(BookingPageResponse.from(
                bookingService.getBookingSummariesByUserId(userId, page, resolvedPageSize)));
    }

    @GetMapping("/{bookingId}")
    public ResponseEntity<BookingResponseEnvelope<BookingDetailResponse>> getByUserIdAndBookingId(
            @PathVariable UUID bookingId,
            @AuthenticationPrincipal UUID userId,
            Authentication authentication
    ) {
        BookingDetailResponse detail = BookingDetailResponse.from(
                bookingService.getBooking(userId, bookingId, isAdmin(authentication)));
        return ResponseEntity.ok(BookingResponseEnvelope.of(detail));
    }

    @DeleteMapping("/{bookingId}")
    public ResponseEntity<Void> cancel(
            @PathVariable UUID bookingId,
            @AuthenticationPrincipal UUID userId,
            Authentication authentication
    ) {
        bookingService.cancelBooking(userId, bookingId, isAdmin(authentication));
        return ResponseEntity.noContent().build();
    }

    private static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }
}
