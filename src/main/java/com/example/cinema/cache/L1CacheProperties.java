package com.example.cinema.cache;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cinema.cache.l1")
public class L1CacheProperties {

    private boolean enabled = true;
    private CacheSpec moviesActive = new CacheSpec(Duration.ofSeconds(60), 500);
    private CacheSpec movieDetail = new CacheSpec(Duration.ofMinutes(5), 2_000);
    private CacheSpec movieScheduling = new CacheSpec(Duration.ofMinutes(5), 2_000);
    private CacheSpec auditoriumActivePage = new CacheSpec(Duration.ofMinutes(5), 200);
    private CacheSpec auditoriumSeatLayout = new CacheSpec(Duration.ofMinutes(30), 500);
    private CacheSpec showtimeAuditorium = new CacheSpec(Duration.ofMinutes(30), 10_000);
    private CacheSpec showtimesByMovieDate = new CacheSpec(Duration.ofSeconds(30), 2_000);
    private CacheSpec showtimeDetail = new CacheSpec(Duration.ofSeconds(60), 5_000);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public CacheSpec getMoviesActive() {
        return moviesActive;
    }

    public void setMoviesActive(CacheSpec moviesActive) {
        this.moviesActive = moviesActive;
    }

    public CacheSpec getMovieDetail() {
        return movieDetail;
    }

    public void setMovieDetail(CacheSpec movieDetail) {
        this.movieDetail = movieDetail;
    }

    public CacheSpec getMovieScheduling() {
        return movieScheduling;
    }

    public void setMovieScheduling(CacheSpec movieScheduling) {
        this.movieScheduling = movieScheduling;
    }

    public CacheSpec getAuditoriumActivePage() {
        return auditoriumActivePage;
    }

    public void setAuditoriumActivePage(CacheSpec auditoriumActivePage) {
        this.auditoriumActivePage = auditoriumActivePage;
    }

    public CacheSpec getAuditoriumSeatLayout() {
        return auditoriumSeatLayout;
    }

    public void setAuditoriumSeatLayout(CacheSpec auditoriumSeatLayout) {
        this.auditoriumSeatLayout = auditoriumSeatLayout;
    }

    public CacheSpec getShowtimeAuditorium() {
        return showtimeAuditorium;
    }

    public void setShowtimeAuditorium(CacheSpec showtimeAuditorium) {
        this.showtimeAuditorium = showtimeAuditorium;
    }

    public CacheSpec getShowtimesByMovieDate() {
        return showtimesByMovieDate;
    }

    public void setShowtimesByMovieDate(CacheSpec showtimesByMovieDate) {
        this.showtimesByMovieDate = showtimesByMovieDate;
    }

    public CacheSpec getShowtimeDetail() {
        return showtimeDetail;
    }

    public void setShowtimeDetail(CacheSpec showtimeDetail) {
        this.showtimeDetail = showtimeDetail;
    }

    public static class CacheSpec {
        private Duration ttl;
        private long maximumSize;

        public CacheSpec() {
        }

        public CacheSpec(Duration ttl, long maximumSize) {
            this.ttl = ttl;
            this.maximumSize = maximumSize;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }

        public long getMaximumSize() {
            return maximumSize;
        }

        public void setMaximumSize(long maximumSize) {
            this.maximumSize = maximumSize;
        }
    }
}
