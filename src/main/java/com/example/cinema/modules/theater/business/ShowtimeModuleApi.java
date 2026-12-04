package com.example.cinema.modules.theater.business;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Public business contract used by Booking to query showtime and seat data.
 */
public interface ShowtimeModuleApi {

    /**
     * Returns only showtime data required by Booking. Returns {@code null}
     * when the showtime does not exist, matching the Booking module contract.
     */
    ShowtimeSnapshot getShowtimeSnapshot(UUID showtimeId);

    /**
     * Locks the showtime until the caller's transaction completes, then returns
     * its current snapshot. Booking must call this inside its write transaction
     * before validating or saving, so cancellation cannot race with a booking.
     */
    ShowtimeSnapshot lockShowtimeForBooking(UUID showtimeId);

    /**
     * Returns showtime metadata without loading the auditorium's physical seat layout.
     * Returns {@code null} when the showtime does not exist.
     */
    default ShowtimeMetadata getShowtimeMetadata(UUID showtimeId) {
        ShowtimeSnapshot snapshot = getShowtimeSnapshot(showtimeId);
        return snapshot == null ? null : new ShowtimeMetadata(
                snapshot.showtimeId(),
                snapshot.auditoriumId(),
                snapshot.startsAt(),
                snapshot.basePrice(),
                snapshot.status()
        );
    }

    /**
     * Locks the showtime until the caller's transaction completes, then returns
     * its lightweight metadata without loading the auditorium's seat layout.
     */
    default ShowtimeMetadata lockShowtimeMetadataForBooking(UUID showtimeId) {
        ShowtimeSnapshot snapshot = lockShowtimeForBooking(showtimeId);
        return snapshot == null ? null : new ShowtimeMetadata(
                snapshot.showtimeId(),
                snapshot.auditoriumId(),
                snapshot.startsAt(),
                snapshot.basePrice(),
                snapshot.status()
        );
    }

    /**
     * Returns the existing seats whose IDs were requested by Booking.
     * The returned list may be shorter than {@code seatIds} when an ID is unknown.
     */
    List<SeatSnapshot> getSeatSnapshots(List<UUID> seatIds);

    /**
     * Finds a showtime snapshot without exposing Theater persistence models.
     *
     * @param showtimeId showtime identifier
     * @return an empty result when the showtime does not exist
     */
    default Optional<ShowtimeSnapshot> findShowtime(UUID showtimeId) {
        return Optional.ofNullable(getShowtimeSnapshot(showtimeId));
    }

    /**
     * Finds physical seats for a showtime without exposing Theater persistence models.
     *
     * @param showtimeId showtime identifier
     * @return an empty result when the showtime does not exist
     */
    default Optional<List<SeatSnapshot>> findShowtimeSeats(UUID showtimeId) {
        return findShowtime(showtimeId).map(ShowtimeSnapshot::seats);
    }

    /**
     * Immutable showtime metadata required by booking write/cancel rules without seat layout.
     */
    record ShowtimeMetadata(
            UUID showtimeId,
            UUID auditoriumId,
            Instant startsAt,
            BigDecimal basePrice,
            ShowtimeState status
    ) {

        public ShowtimeMetadata {
            Objects.requireNonNull(showtimeId, "showtimeId must not be null");
            Objects.requireNonNull(auditoriumId, "auditoriumId must not be null");
            Objects.requireNonNull(startsAt, "startsAt must not be null");
            Objects.requireNonNull(basePrice, "basePrice must not be null");
            Objects.requireNonNull(status, "status must not be null");
            if (basePrice.signum() < 0) {
                throw new IllegalArgumentException("basePrice must not be negative");
            }
        }
    }

    /**
     * Immutable showtime data required by booking rules and seat availability.
     */
    record ShowtimeSnapshot(
            UUID showtimeId,
            UUID auditoriumId,
            Instant startsAt,
            BigDecimal basePrice,
            ShowtimeState status,
            List<SeatSnapshot> seats
    ) {

        public ShowtimeSnapshot {
            Objects.requireNonNull(showtimeId, "showtimeId must not be null");
            Objects.requireNonNull(auditoriumId, "auditoriumId must not be null");
            Objects.requireNonNull(startsAt, "startsAt must not be null");
            Objects.requireNonNull(basePrice, "basePrice must not be null");
            Objects.requireNonNull(status, "status must not be null");
            Objects.requireNonNull(seats, "seats must not be null");
            if (basePrice.signum() < 0) {
                throw new IllegalArgumentException("basePrice must not be negative");
            }
            seats = List.copyOf(seats);
        }
    }

    /**
     * Immutable seat data needed for price calculation and seat responses.
     */
    record SeatSnapshot(UUID seatId, UUID auditoriumId, String rowLabel, int seatNumber, SeatKind type) {

        public SeatSnapshot {
            Objects.requireNonNull(seatId, "seatId must not be null");
            Objects.requireNonNull(auditoriumId, "auditoriumId must not be null");
            Objects.requireNonNull(rowLabel, "rowLabel must not be null");
            Objects.requireNonNull(type, "type must not be null");
            if (rowLabel.isBlank()) {
                throw new IllegalArgumentException("rowLabel must not be blank");
            }
            if (seatNumber <= 0) {
                throw new IllegalArgumentException("seatNumber must be greater than zero");
            }
        }
    }

    enum ShowtimeState {
        SCHEDULED,
        CANCELLED,
        FINISHED
    }

    enum SeatKind {
        STANDARD,
        VIP
    }
}
