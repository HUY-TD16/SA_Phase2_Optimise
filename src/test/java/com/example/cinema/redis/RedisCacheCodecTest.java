package com.example.cinema.redis;

import com.example.cinema.cache.CacheNames;
import com.example.cinema.modules.movie.business.AgeRating;
import com.example.cinema.modules.movie.business.Movie;
import com.example.cinema.modules.movie.business.MovieModuleApi;
import com.example.cinema.modules.movie.business.MoviePage;
import com.example.cinema.modules.movie.business.MovieStatus;
import com.example.cinema.modules.theater.business.Auditorium;
import com.example.cinema.modules.theater.business.AuditoriumPage;
import com.example.cinema.modules.theater.business.AuditoriumStatus;
import com.example.cinema.modules.theater.business.AuditoriumWithSeats;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.Showtime;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi;
import com.example.cinema.modules.theater.business.ShowtimeStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RedisCacheCodecTest {

    private static final Instant NOW = Instant.parse("2030-11-01T12:00:00Z");
    private final RedisCacheCodec codec = new RedisCacheCodec(new ObjectMapper());

    @Test
    void roundTripsAllSupportedL2CacheTypesAsJson() {
        UUID movieId = UUID.randomUUID();
        UUID roomId = UUID.randomUUID();
        UUID seatId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();

        Movie movie = new Movie(movieId, "Interstellar", "Space", 169, AgeRating.T13,
                LocalDate.of(2026, 10, 1), null, MovieStatus.NOW_SHOWING, NOW, NOW, null);

        // movies_active
        MoviePage decodedPage = (MoviePage) codec.deserialize(
                CacheNames.MOVIES_ACTIVE,
                codec.serialize(CacheNames.MOVIES_ACTIVE, new MoviePage(List.of(movie), 1)));
        assertThat(decodedPage.getTotalItems()).isEqualTo(1);
        assertThat(decodedPage.getItems()).singleElement().extracting(Movie::getTitle).isEqualTo("Interstellar");

        // movie_detail present & null sentinel (Spring Cache unwraps Optional.empty() -> null)
        Movie decodedDetail = (Movie) codec.deserialize(
                CacheNames.MOVIE_DETAIL,
                codec.serialize(CacheNames.MOVIE_DETAIL, movie));
        assertThat(decodedDetail.getId()).isEqualTo(movieId);
        assertThat(codec.deserialize(
                CacheNames.MOVIE_DETAIL,
                codec.serialize(CacheNames.MOVIE_DETAIL, null))).isNull();

        // movie_scheduling
        var movieSnapshot = new MovieModuleApi.MovieSnapshot(movieId, 169);
        assertThat(codec.deserialize(
                CacheNames.MOVIE_SCHEDULING,
                codec.serialize(CacheNames.MOVIE_SCHEDULING, movieSnapshot)))
                .isEqualTo(movieSnapshot);

        // auditorium_active_page (full & summary)
        var room = new Auditorium(roomId, "IMAX 1", AuditoriumStatus.ACTIVE, null, NOW, NOW);
        var seat = new Seat(seatId, roomId, "A", 1, SeatType.VIP);
        var auditoriumPage = new AuditoriumPage(List.of(new AuditoriumWithSeats(room, List.of(seat))), 0, 20, 1, 1);
        assertThat(codec.deserialize(
                CacheNames.AUDITORIUM_ACTIVE_PAGE,
                codec.serialize(CacheNames.AUDITORIUM_ACTIVE_PAGE, auditoriumPage)))
                .isEqualTo(auditoriumPage);

        var summaryPage = new AuditoriumPage(List.of(new AuditoriumWithSeats(room, 250, List.of())), 0, 20, 1, 1);
        assertThat(codec.deserialize(
                CacheNames.AUDITORIUM_ACTIVE_PAGE,
                codec.serialize(CacheNames.AUDITORIUM_ACTIVE_PAGE, summaryPage)))
                .isEqualTo(summaryPage);

        // auditorium_seat_layout
        var seatSnapshots = List.of(new ShowtimeModuleApi.SeatSnapshot(seatId, roomId, "A", 1, ShowtimeModuleApi.SeatKind.VIP));
        assertThat(codec.deserialize(
                CacheNames.AUDITORIUM_SEAT_LAYOUT,
                codec.serialize(CacheNames.AUDITORIUM_SEAT_LAYOUT, seatSnapshots)))
                .isEqualTo(seatSnapshots);

        // showtime_auditorium
        assertThat(codec.deserialize(
                CacheNames.SHOWTIME_AUDITORIUM,
                codec.serialize(CacheNames.SHOWTIME_AUDITORIUM, roomId)))
                .isEqualTo(roomId);

        // showtimes_by_movie_date & showtime_detail
        var showtime = new Showtime(showtimeId, movieId, roomId, NOW.plusSeconds(3600), NOW.plusSeconds(11700),
                new BigDecimal("120000.00"), ShowtimeStatus.SCHEDULED, NOW, NOW);
        String showtimeListJson = codec.serialize(CacheNames.SHOWTIMES_BY_MOVIE_DATE, List.of(showtime));
        assertThat(showtimeListJson).contains(showtimeId.toString()).contains("SCHEDULED");
        assertThat(codec.deserialize(CacheNames.SHOWTIMES_BY_MOVIE_DATE, showtimeListJson))
                .isEqualTo(List.of(showtime));
        assertThat(codec.deserialize(
                CacheNames.SHOWTIME_DETAIL,
                codec.serialize(CacheNames.SHOWTIME_DETAIL, showtime)))
                .isEqualTo(showtime);
    }

    @Test
    void appliesBoundedTtlJitterAndCircuitBreakerCooldown() {
        Duration base = Duration.ofSeconds(60);
        for (int i = 0; i < 50; i++) {
            Duration jittered = TwoLevelCache.applyJitter(base, 0.2);
            assertThat(jittered).isBetween(base, Duration.ofSeconds(72));
        }

        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RedisCircuitBreaker breaker = new RedisCircuitBreaker(Duration.ofSeconds(5), clock::get);
        assertThat(breaker.isAvailable()).isTrue();

        breaker.recordFailure("GET", new RuntimeException("connection refused"));
        assertThat(breaker.isAvailable()).isFalse();

        clock.addAndGet(Duration.ofSeconds(4).toNanos());
        assertThat(breaker.isAvailable()).isFalse();

        clock.addAndGet(Duration.ofSeconds(2).toNanos());
        assertThat(breaker.isAvailable()).isTrue();

        breaker.recordSuccess();
        assertThat(breaker.isAvailable()).isTrue();
    }
}
