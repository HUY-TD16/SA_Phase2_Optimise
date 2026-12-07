package com.example.cinema.modules.booking.api;

import com.example.cinema.cache.AsyncBookingPort;
import com.example.cinema.cache.AsyncBookingPort.AsyncBookingTicket;
import com.example.cinema.cache.AsyncBookingPort.EnqueueResult;
import com.example.cinema.cache.AsyncBookingPort.EnqueueStatus;
import com.example.cinema.shared.api.ErrorResponse;
import com.example.cinema.shared.api.RequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityRequirement(name = "bearerAuth")
@RequestMapping("/api/v1/bookings/async")
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class AsyncBookingController {

    private final AsyncBookingPort asyncBookingPort;

    public AsyncBookingController(ObjectProvider<AsyncBookingPort> asyncBookingPortProvider) {
        this.asyncBookingPort = asyncBookingPortProvider.getIfAvailable(() -> AsyncBookingPort.NO_OP);
    }

    @PostMapping
    @Operation(summary = "Enqueue a booking request into Redis Streams for spike-load absorption")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Booking request accepted and queued"),
            @ApiResponse(responseCode = "422", description = "Invalid booking payload"),
            @ApiResponse(responseCode = "503", description = "Async booking queue temporarily unavailable")
    })
    public ResponseEntity<?> enqueue(
            @RequestBody CreateBookingRequest request,
            @AuthenticationPrincipal UUID userId,
            HttpServletRequest httpRequest
    ) {
        UUID showtimeId = request == null ? null : request.getShowtimeId();
        List<UUID> seatIds = request == null ? null : request.getSeatIds();
        validateRequest(userId, showtimeId, seatIds);

        EnqueueResult result = asyncBookingPort.enqueueBooking(userId, showtimeId, seatIds);
        if (result.status() != EnqueueStatus.QUEUED) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse.of(
                    "BOOKING_QUEUE_UNAVAILABLE",
                    "Async booking queue is temporarily unavailable",
                    RequestIdFilter.get(httpRequest)));
        }

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new AsyncBookingAcceptedResponse(
                result.requestId(),
                "QUEUED",
                showtimeId,
                seatIds.stream().sorted().toList(),
                result.streamRecordId(),
                result.queuedAt()));
    }

    @GetMapping("/{requestId}")
    @Operation(summary = "Check status of an asynchronously queued booking request")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Status retrieved"),
            @ApiResponse(responseCode = "404", description = "Async booking request not found")
    })
    public ResponseEntity<?> getStatus(
            @PathVariable UUID requestId,
            @AuthenticationPrincipal UUID userId,
            HttpServletRequest httpRequest
    ) {
        return asyncBookingPort.findStatus(requestId, userId)
                .<ResponseEntity<?>>map(ticket -> ResponseEntity.ok(AsyncBookingStatusResponse.from(ticket)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.of(
                        "ASYNC_BOOKING_NOT_FOUND",
                        "Async booking request not found",
                        RequestIdFilter.get(httpRequest))));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorResponse> invalidRequest(IllegalArgumentException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(ErrorResponse.of(
                "VALIDATION_ERROR", ex.getMessage(), RequestIdFilter.get(request)));
    }

    private static void validateRequest(UUID userId, UUID showtimeId, List<UUID> seatIds) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        if (showtimeId == null) {
            throw new IllegalArgumentException("showtimeId must not be null");
        }
        if (seatIds == null || seatIds.isEmpty() || seatIds.size() > 8) {
            throw new IllegalArgumentException("Booking must contain from 1 to 8 seats");
        }
        if (seatIds.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("seatIds must not contain null");
        }
        if (new HashSet<>(seatIds).size() != seatIds.size()) {
            throw new IllegalArgumentException("seatIds must not contain duplicate IDs");
        }
    }

    public record AsyncBookingAcceptedResponse(
            UUID requestId,
            String status,
            UUID showtimeId,
            List<UUID> seatIds,
            String streamRecordId,
            Instant queuedAt
    ) {
    }

    public record AsyncBookingStatusResponse(
            UUID requestId,
            String status,
            UUID showtimeId,
            List<UUID> seatIds,
            UUID bookingId,
            String bookingCode,
            BigDecimal totalAmount,
            String errorCode,
            String errorMessage,
            Instant updatedAt
    ) {
        static AsyncBookingStatusResponse from(AsyncBookingTicket ticket) {
            return new AsyncBookingStatusResponse(
                    ticket.requestId(),
                    ticket.state().name(),
                    ticket.showtimeId(),
                    ticket.seatIds(),
                    ticket.bookingId(),
                    ticket.bookingCode(),
                    ticket.totalAmount(),
                    ticket.errorCode(),
                    ticket.errorMessage(),
                    ticket.updatedAt());
        }
    }
}
