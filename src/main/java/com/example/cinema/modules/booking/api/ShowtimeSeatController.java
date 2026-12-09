package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatKind;
import com.example.cinema.modules.theater.business.ShowtimeNotFoundException;
import com.example.cinema.shared.api.ErrorResponse;
import com.example.cinema.shared.api.RequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Enumeration;
import java.util.Locale;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "cinema.booking.enabled", havingValue = "true", matchIfMissing = true)
public class ShowtimeSeatController {

    static final int GZIP_MIN_RESPONSE_BYTES = 512;

    private final BookingService bookingService;
    private final SeatMapPayloadCache payloadCache;

    public ShowtimeSeatController(BookingService bookingService) {
        this.bookingService = bookingService;
        this.payloadCache = new SeatMapPayloadCache();
    }

    @GetMapping(value = "/api/v1/showtimes/{id}/seats", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get physical seats and current availability for a showtime")
    @ApiResponse(
            responseCode = "200",
            description = "Physical seats and current availability for the showtime",
            content = @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    array = @ArraySchema(schema = @Schema(implementation = SeatResponse.class))
            )
    )
    @ApiResponse(responseCode = "404", description = "Showtime not found")
    public ResponseEntity<byte[]> list(@PathVariable UUID id, HttpServletRequest request) {
        boolean wantsGzip = acceptsGzip(request);
        SeatMapPayloadCache.SeatMapPayload payload = payloadCache.resolve(id, bookingService, wantsGzip);
        byte[] raw = payload.rawJson();
        if (raw.length >= GZIP_MIN_RESPONSE_BYTES && wantsGzip) {
            byte[] gz = payload.getOrBuildGzip();
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                    .header(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING)
                    .contentLength(gz.length)
                    .body(gz);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING)
                .contentLength(raw.length)
                .body(raw);
    }

    private static boolean acceptsGzip(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        Enumeration<String> values = request.getHeaders(HttpHeaders.ACCEPT_ENCODING);
        if (values == null) {
            return false;
        }
        while (values.hasMoreElements()) {
            String header = values.nextElement();
            if (header == null) {
                continue;
            }
            for (String token : header.split(",")) {
                String[] parts = token.trim().toLowerCase(Locale.ROOT).split(";");
                if (parts.length == 0 || !"gzip".equals(parts[0].trim())) {
                    continue;
                }
                boolean allowed = true;
                for (int i = 1; i < parts.length; i++) {
                    String param = parts[i].trim();
                    if (param.startsWith("q=")) {
                        try {
                            allowed = Double.parseDouble(param.substring(2).trim()) > 0.0;
                        } catch (NumberFormatException ignored) {
                            allowed = false;
                        }
                    }
                }
                if (allowed) {
                    return true;
                }
            }
        }
        return false;
    }

    @ExceptionHandler(ShowtimeNotFoundException.class)
    ResponseEntity<ErrorResponse> showtimeNotFound(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.of(
                "SHOWTIME_NOT_FOUND", "Showtime not found", RequestIdFilter.get(request)));
    }

    public record SeatResponse(UUID id, String row, int number, SeatKind type, String status) {
    }
}
