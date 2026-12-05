package com.example.cinema.cache;

import com.example.cinema.modules.booking.business.BookingRepository;
import com.example.cinema.modules.identity.business.UserRepository;
import com.example.cinema.modules.movie.business.AgeRating;
import com.example.cinema.modules.movie.business.Movie;
import com.example.cinema.modules.movie.business.MovieRepository;
import com.example.cinema.modules.movie.business.MovieService;
import com.example.cinema.modules.movie.business.MovieStatus;
import com.example.cinema.modules.theater.business.AuditoriumRepository;
import com.example.cinema.modules.theater.business.SeatRepository;
import com.example.cinema.modules.theater.business.ShowtimeRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NoOpCacheManager;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration",
        "management.endpoint.health.group.readiness.include=readinessState",
        "cinema.cache.l1.enabled=false"
})
@ActiveProfiles("test")
class L1CacheDisabledTest {

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private MovieService movieService;

    @MockitoBean(name = "jpaMovieRepository")
    private MovieRepository movieRepository;

    @MockitoBean(name = "userRepositoryAdapter")
    private UserRepository userRepository;

    @MockitoBean(name = "auditoriumRepositoryAdapter")
    private AuditoriumRepository auditoriumRepository;

    @MockitoBean(name = "seatRepositoryAdapter")
    private SeatRepository seatRepository;

    @MockitoBean(name = "showtimeRepositoryAdapter")
    private ShowtimeRepository showtimeRepository;

    @MockitoBean(name = "bookingRepositoryAdapter")
    private BookingRepository bookingRepository;

    @Test
    void usesNoOpCacheManagerWhenFeatureFlagIsDisabled() {
        assertThat(cacheManager).isInstanceOf(NoOpCacheManager.class);

        UUID movieId = UUID.randomUUID();
        Instant now = Instant.parse("2030-10-23T10:00:00Z");
        Movie movie = new Movie(movieId, "NoCache Movie", "Desc", 110, AgeRating.P,
                LocalDate.of(2026, 10, 1), null, MovieStatus.NOW_SHOWING, now, now, null);
        when(movieRepository.findUndeletedById(movieId)).thenReturn(Optional.of(movie));

        movieService.getById(movieId);
        movieService.getById(movieId);

        verify(movieRepository, times(2)).findUndeletedById(movieId);
    }
}
