package com.example.cinema.modules.theater.business;

import com.example.cinema.cache.CacheNames;
import com.example.cinema.modules.movie.business.MovieModuleApi;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatKind;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeMetadata;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeSnapshot;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.ShowtimeState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

public class ShowtimeService implements ShowtimeModuleApi {

    private static final Duration CLEANUP_BUFFER = Duration.ofMinutes(15);

    private final ShowtimeRepository showtimeRepository;
    private final AuditoriumRepository auditoriumRepository;
    private final SeatRepository seatRepository;
    private final MovieModuleApi movieModuleApi;
    private final Clock clock;
    private final List<ShowtimeCancellationGuard> cancellationGuards;

    public ShowtimeService(
            ShowtimeRepository showtimeRepository,
            AuditoriumRepository auditoriumRepository,
            SeatRepository seatRepository,
            MovieModuleApi movieModuleApi,
            Clock clock
    ) {
        this(showtimeRepository, auditoriumRepository, seatRepository, movieModuleApi, clock, List.of());
    }

    public ShowtimeService(
            ShowtimeRepository showtimeRepository,
            AuditoriumRepository auditoriumRepository,
            SeatRepository seatRepository,
            MovieModuleApi movieModuleApi,
            Clock clock,
            List<ShowtimeCancellationGuard> cancellationGuards
    ) {
        this.showtimeRepository = showtimeRepository;
        this.auditoriumRepository = auditoriumRepository;
        this.seatRepository = seatRepository;
        this.movieModuleApi = movieModuleApi;
        this.clock = clock;
        this.cancellationGuards = List.copyOf(cancellationGuards);
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.SHOWTIMES_BY_MOVIE_DATE, allEntries = true),
            @CacheEvict(cacheNames = CacheNames.SHOWTIME_AUDITORIUM, key = "#result.id()")
    })
    public Showtime create(CreateShowtimeCommand command) {
        MovieModuleApi.MovieSnapshot movie = movieModuleApi
                .findMovieForScheduling(command.movieId())
                .orElseThrow(() -> new MovieNotFoundException(command.movieId()));
        Auditorium auditorium = auditoriumRepository.findByIdForUpdate(command.auditoriumId())
                .orElseThrow(() -> new AuditoriumNotFoundException(command.auditoriumId()));
        if (!auditorium.isActive()) {
            throw new TheaterBusinessException("Auditorium is not active: " + auditorium.id());
        }

        Instant now = clock.instant();
        if (!command.startsAt().isAfter(now)) {
            throw new TheaterBusinessException("Showtime must start in the future");
        }
        Instant endsAt = command.startsAt()
                .plus(Duration.ofMinutes(movie.durationMinutes()))
                .plus(CLEANUP_BUFFER);
        if (showtimeRepository.existsOverlapping(command.auditoriumId(), command.startsAt(), endsAt)) {
            throw new ScheduleOverlapException(command.auditoriumId());
        }

        Showtime showtime = new Showtime(
                UUID.randomUUID(),
                command.movieId(),
                command.auditoriumId(),
                command.startsAt(),
                endsAt,
                command.basePrice(),
                ShowtimeStatus.SCHEDULED,
                now,
                now
        );
        return showtimeRepository.save(showtime);
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheNames.SHOWTIME_DETAIL, key = "#showtimeId", condition = "#showtimeId != null", sync = true)
    public Showtime findById(UUID showtimeId) {
        return showtimeRepository.findById(showtimeId)
                .orElseThrow(() -> new ShowtimeNotFoundException(showtimeId));
    }

    @Transactional(readOnly = true)
    public List<Showtime> findByMovieIdAndStartsAtBetween(UUID movieId, Instant from, Instant to) {
        return showtimeRepository.findByMovieIdAndStartsAtBetween(movieId, from, to);
    }

    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = CacheNames.SHOWTIMES_BY_MOVIE_DATE,
            key = "#movieId + ':' + #from.toEpochMilli() + ':' + #to.toEpochMilli()",
            condition = "#movieId != null and #from != null and #to != null",
            sync = true
    )
    public List<Showtime> findScheduledByMovieIdAndStartsAtBetween(UUID movieId, Instant from, Instant to) {
        return showtimeRepository.findScheduledByMovieIdAndStartsAtBetween(movieId, from, to);
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.SHOWTIMES_BY_MOVIE_DATE, allEntries = true),
            @CacheEvict(cacheNames = CacheNames.SHOWTIME_DETAIL, key = "#showtimeId", condition = "#showtimeId != null")
    })
    public void cancel(UUID showtimeId) {
        Showtime showtime = showtimeRepository.findByIdForUpdate(showtimeId)
                .orElseThrow(() -> new ShowtimeNotFoundException(showtimeId));
        Instant now = clock.instant();
        if (showtime.status() != ShowtimeStatus.SCHEDULED || !showtime.startsAt().isAfter(now)) {
            throw new TheaterBusinessException("Showtime cannot be cancelled: " + showtimeId);
        }
        cancellationGuards.forEach(guard -> guard.checkCancellationAllowed(showtimeId));
        showtimeRepository.save(new Showtime(
                showtime.id(),
                showtime.movieId(),
                showtime.auditoriumId(),
                showtime.startsAt(),
                showtime.endsAt(),
                showtime.basePrice(),
                ShowtimeStatus.CANCELLED,
                showtime.createdAt(),
                now
        ));
    }

    @Override
    @Transactional(readOnly = true)
    public ShowtimeSnapshot getShowtimeSnapshot(UUID showtimeId) {
        if (showtimeId == null) {
            return null;
        }
        return showtimeRepository.findById(showtimeId).map(this::toSnapshot).orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<List<SeatSnapshot>> findShowtimeSeats(UUID showtimeId) {
        if (showtimeId == null) {
            return Optional.empty();
        }
        return showtimeRepository.findAuditoriumIdById(showtimeId)
                .map(seatRepository::findSeatSnapshotsByAuditoriumId);
    }

    @Override
    public ShowtimeMetadata getShowtimeMetadata(UUID showtimeId) {
        if (showtimeId == null) {
            return null;
        }
        return showtimeRepository.findById(showtimeId).map(this::toMetadata).orElse(null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ShowtimeSnapshot lockShowtimeForBooking(UUID showtimeId) {
        return showtimeRepository.findByIdForShare(showtimeId).map(this::toSnapshot).orElse(null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ShowtimeMetadata lockShowtimeMetadataForBooking(UUID showtimeId) {
        if (showtimeId == null) {
            return null;
        }
        return showtimeRepository.findByIdForShare(showtimeId).map(this::toMetadata).orElse(null);
    }

    @Override
    public List<SeatSnapshot> getSeatSnapshots(List<UUID> seatIds) {
        if (seatIds == null || seatIds.isEmpty()) {
            return List.of();
        }
        return seatRepository.findByIds(seatIds).stream()
                .map(this::toSnapshot)
                .toList();
    }

    private ShowtimeMetadata toMetadata(Showtime showtime) {
        return new ShowtimeMetadata(
                showtime.id(),
                showtime.auditoriumId(),
                showtime.startsAt(),
                showtime.basePrice(),
                toShowtimeState(showtime.status())
        );
    }

    private ShowtimeSnapshot toSnapshot(Showtime showtime) {
        return new ShowtimeSnapshot(
                    showtime.id(),
                    showtime.auditoriumId(),
                    showtime.startsAt(),
                    showtime.basePrice(),
                    toShowtimeState(showtime.status()),
                    seatRepository.findByAuditoriumId(showtime.auditoriumId()).stream()
                            .map(this::toSnapshot).toList());
    }

    private ShowtimeState toShowtimeState(ShowtimeStatus status) {
        return switch (status) {
            case SCHEDULED -> ShowtimeState.SCHEDULED;
            case CANCELLED -> ShowtimeState.CANCELLED;
            case FINISHED -> ShowtimeState.FINISHED;
        };
    }

    private SeatSnapshot toSnapshot(Seat seat) {
        return new SeatSnapshot(seat.id(), seat.auditoriumId(), seat.rowLabel(), seat.seatNumber(),
                seat.type() == SeatType.VIP ? SeatKind.VIP : SeatKind.STANDARD);
    }
}
