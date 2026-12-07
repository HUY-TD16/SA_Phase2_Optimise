package com.example.cinema.modules.booking.api;

import com.example.cinema.cache.SeatHoldPort;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.SeatAvailabilitySummary;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeNotFoundException;
import com.example.cinema.shared.api.ErrorResponse;
import com.example.cinema.shared.api.RequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityRequirement(name = "bearerAuth")
@RequestMapping("/api/v1/showtimes/{showtimeId}/seats/holds")
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class SeatHoldController {

    private final BookingService bookingService;
    private final SeatHoldPort seatHoldPort;

    public SeatHoldController(
            BookingService bookingService,
            ObjectProvider<SeatHoldPort> seatHoldPortProvider
    ) {
        this.bookingService = bookingService;
        this.seatHoldPort = seatHoldPortProvider.getIfAvailable(() -> SeatHoldPort.NO_OP);
    }

    @PostMapping
    @Operation(summary = "Atomically hold 1 to 8 seats for 5 minutes in Redis (SETNX with TTL)")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Seats held atomically"),
            @ApiResponse(responseCode = "404", description = "Showtime not found"),
            @ApiResponse(responseCode = "409", description = "Seat already booked or held by another user"),
            @ApiResponse(responseCode = "422", description = "Invalid seat selection"),
            @ApiResponse(responseCode = "503", description = "Seat hold service temporarily unavailable")
    })
    public ResponseEntity<?> holdSeats(
            @PathVariable UUID showtimeId,
            @RequestBody SeatHoldRequest request,
            @AuthenticationPrincipal UUID userId,
            HttpServletRequest httpRequest
    ) {
        List<UUID> requestedSeatIds = validateSeatIds(request == null ? null : request.seatIds());
        List<UUID> sortedSeatIds = requestedSeatIds.stream().sorted().toList();

        SeatAvailabilitySummary summary = bookingService.getSeatAvailabilitySummary(showtimeId);
        Set<UUID> validSeatIds = HashSet.newHashSet(summary.seats().size());
        for (SeatSnapshot seat : summary.seats()) {
            validSeatIds.add(seat.seatId());
        }
        Set<UUID> bookedSeatIds = summary.bookedSeatIds();
        for (UUID seatId : sortedSeatIds) {
            if (!validSeatIds.contains(seatId)) {
                throw new IllegalArgumentException("Seat does not belong to showtime auditorium");
            }
            if (bookedSeatIds.contains(seatId)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse.of(
                        "SEAT_ALREADY_BOOKED",
                        "Seat has already been booked",
                        RequestIdFilter.get(httpRequest)));
            }
        }

        SeatHoldPort.HoldResult result = seatHoldPort.holdSeats(showtimeId, sortedSeatIds, userId);
        return switch (result.status()) {
            case ACQUIRED -> ResponseEntity.status(HttpStatus.CREATED).body(new SeatHoldResponse(
                    showtimeId,
                    userId,
                    result.seatIds(),
                    result.ttlSeconds(),
                    result.expiresAt()));
            case CONFLICT -> ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse.of(
                    "SEAT_ALREADY_HELD",
                    "Seat is currently held by another user",
                    RequestIdFilter.get(httpRequest)));
            case UNAVAILABLE -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse.of(
                    "SEAT_HOLD_UNAVAILABLE",
                    "Seat hold service is temporarily unavailable",
                    RequestIdFilter.get(httpRequest)));
        };
    }

    @DeleteMapping
    @Operation(summary = "Release held seats owned by the authenticated user")
    @ApiResponse(responseCode = "204", description = "Holds released")
    public ResponseEntity<Void> releaseSeats(
            @PathVariable UUID showtimeId,
            @RequestBody SeatHoldRequest request,
            @AuthenticationPrincipal UUID userId
    ) {
        List<UUID> seatIds = validateSeatIds(request == null ? null : request.seatIds());
        seatHoldPort.releaseSeats(showtimeId, seatIds, userId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    @Operation(summary = "List active temporary seat holds for a showtime")
    @ApiResponse(responseCode = "404", description = "Showtime not found")
    public List<ActiveSeatHoldResponse> listHolds(
            @PathVariable UUID showtimeId,
            @RequestParam(required = false) List<UUID> seatIds,
            @AuthenticationPrincipal UUID userId
    ) {
        List<UUID> targetSeatIds;
        if (seatIds != null && !seatIds.isEmpty()) {
            targetSeatIds = seatIds;
        } else {
            SeatAvailabilitySummary summary = bookingService.getSeatAvailabilitySummary(showtimeId);
            targetSeatIds = new ArrayList<>(summary.seats().size());
            for (SeatSnapshot seat : summary.seats()) {
                targetSeatIds.add(seat.seatId());
            }
        }
        List<SeatHoldPort.SeatHoldState> states = seatHoldPort.getHolds(showtimeId, targetSeatIds);
        List<ActiveSeatHoldResponse> responses = new ArrayList<>(states.size());
        for (SeatHoldPort.SeatHoldState state : states) {
            if (!state.bookedGuard() && state.ttlSeconds() > 0) {
                responses.add(new ActiveSeatHoldResponse(
                        state.seatId(),
                        Objects.equals(userId, state.holderUserId()),
                        state.ttlSeconds()));
            }
        }
        return responses;
    }

    @ExceptionHandler(ShowtimeNotFoundException.class)
    ResponseEntity<ErrorResponse> showtimeNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.of(
                "SHOWTIME_NOT_FOUND", "Showtime not found", RequestIdFilter.get(request)));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorResponse> invalidRequest(IllegalArgumentException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(ErrorResponse.of(
                "VALIDATION_ERROR", ex.getMessage(), RequestIdFilter.get(request)));
    }

    private static List<UUID> validateSeatIds(List<UUID> seatIds) {
        if (seatIds == null || seatIds.isEmpty() || seatIds.size() > 8) {
            throw new IllegalArgumentException("Seat hold must contain from 1 to 8 seats");
        }
        if (seatIds.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("seatIds must not contain null");
        }
        if (new HashSet<>(seatIds).size() != seatIds.size()) {
            throw new IllegalArgumentException("seatIds must not contain duplicate IDs");
        }
        return seatIds;
    }

    public record SeatHoldRequest(List<UUID> seatIds) {
    }

    public record SeatHoldResponse(
            UUID showtimeId,
            UUID userId,
            List<UUID> seatIds,
            long ttlSeconds,
            Instant expiresAt
    ) {
    }

    public record ActiveSeatHoldResponse(
            UUID seatId,
            boolean heldByCurrentUser,
            long ttlSeconds
    ) {
    }
}
