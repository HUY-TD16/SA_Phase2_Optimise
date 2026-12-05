package com.example.cinema.redis;

import com.example.cinema.cache.CacheNames;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cinema.cache.l2")
public class L2CacheProperties {

    private boolean enabled = true;
    private String keyPrefix = "cinema:cache:v1";
    private double ttlJitterRatio = 0.2;
    private Duration circuitBreakerOpenDuration = Duration.ofSeconds(5);
    private Duration stampedeLockTtl = Duration.ofSeconds(3);
    private int stampedeWaitRetries = 3;
    private long stampedeWaitBackoffMs = 35;

    private Duration moviesActiveTtl = Duration.ofSeconds(120);
    private Duration movieDetailTtl = Duration.ofMinutes(10);
    private Duration movieSchedulingTtl = Duration.ofMinutes(10);
    private Duration auditoriumActivePageTtl = Duration.ofMinutes(10);
    private Duration auditoriumSeatLayoutTtl = Duration.ofMinutes(60);
    private Duration showtimeAuditoriumTtl = Duration.ofMinutes(60);
    private Duration showtimesByMovieDateTtl = Duration.ofSeconds(90);
    private Duration showtimeDetailTtl = Duration.ofSeconds(120);
    private Duration bookedSeatsTtl = Duration.ofSeconds(60);

    public Duration ttlFor(String cacheName) {
        return switch (cacheName) {
            case CacheNames.MOVIES_ACTIVE -> moviesActiveTtl;
            case CacheNames.MOVIE_DETAIL -> movieDetailTtl;
            case CacheNames.MOVIE_SCHEDULING -> movieSchedulingTtl;
            case CacheNames.AUDITORIUM_ACTIVE_PAGE -> auditoriumActivePageTtl;
            case CacheNames.AUDITORIUM_SEAT_LAYOUT -> auditoriumSeatLayoutTtl;
            case CacheNames.SHOWTIME_AUDITORIUM -> showtimeAuditoriumTtl;
            case CacheNames.SHOWTIMES_BY_MOVIE_DATE -> showtimesByMovieDateTtl;
            case CacheNames.SHOWTIME_DETAIL -> showtimeDetailTtl;
            default -> Duration.ofSeconds(60);
        };
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public void setKeyPrefix(String keyPrefix) {
        this.keyPrefix = keyPrefix;
    }

    public double getTtlJitterRatio() {
        return ttlJitterRatio;
    }

    public void setTtlJitterRatio(double ttlJitterRatio) {
        this.ttlJitterRatio = ttlJitterRatio;
    }

    public Duration getCircuitBreakerOpenDuration() {
        return circuitBreakerOpenDuration;
    }

    public void setCircuitBreakerOpenDuration(Duration circuitBreakerOpenDuration) {
        this.circuitBreakerOpenDuration = circuitBreakerOpenDuration;
    }

    public Duration getStampedeLockTtl() {
        return stampedeLockTtl;
    }

    public void setStampedeLockTtl(Duration stampedeLockTtl) {
        this.stampedeLockTtl = stampedeLockTtl;
    }

    public int getStampedeWaitRetries() {
        return stampedeWaitRetries;
    }

    public void setStampedeWaitRetries(int stampedeWaitRetries) {
        this.stampedeWaitRetries = stampedeWaitRetries;
    }

    public long getStampedeWaitBackoffMs() {
        return stampedeWaitBackoffMs;
    }

    public void setStampedeWaitBackoffMs(long stampedeWaitBackoffMs) {
        this.stampedeWaitBackoffMs = stampedeWaitBackoffMs;
    }

    public Duration getMoviesActiveTtl() {
        return moviesActiveTtl;
    }

    public void setMoviesActiveTtl(Duration moviesActiveTtl) {
        this.moviesActiveTtl = moviesActiveTtl;
    }

    public Duration getMovieDetailTtl() {
        return movieDetailTtl;
    }

    public void setMovieDetailTtl(Duration movieDetailTtl) {
        this.movieDetailTtl = movieDetailTtl;
    }

    public Duration getMovieSchedulingTtl() {
        return movieSchedulingTtl;
    }

    public void setMovieSchedulingTtl(Duration movieSchedulingTtl) {
        this.movieSchedulingTtl = movieSchedulingTtl;
    }

    public Duration getAuditoriumActivePageTtl() {
        return auditoriumActivePageTtl;
    }

    public void setAuditoriumActivePageTtl(Duration auditoriumActivePageTtl) {
        this.auditoriumActivePageTtl = auditoriumActivePageTtl;
    }

    public Duration getAuditoriumSeatLayoutTtl() {
        return auditoriumSeatLayoutTtl;
    }

    public void setAuditoriumSeatLayoutTtl(Duration auditoriumSeatLayoutTtl) {
        this.auditoriumSeatLayoutTtl = auditoriumSeatLayoutTtl;
    }

    public Duration getShowtimeAuditoriumTtl() {
        return showtimeAuditoriumTtl;
    }

    public void setShowtimeAuditoriumTtl(Duration showtimeAuditoriumTtl) {
        this.showtimeAuditoriumTtl = showtimeAuditoriumTtl;
    }

    public Duration getShowtimesByMovieDateTtl() {
        return showtimesByMovieDateTtl;
    }

    public void setShowtimesByMovieDateTtl(Duration showtimesByMovieDateTtl) {
        this.showtimesByMovieDateTtl = showtimesByMovieDateTtl;
    }

    public Duration getShowtimeDetailTtl() {
        return showtimeDetailTtl;
    }

    public void setShowtimeDetailTtl(Duration showtimeDetailTtl) {
        this.showtimeDetailTtl = showtimeDetailTtl;
    }

    public Duration getBookedSeatsTtl() {
        return bookedSeatsTtl;
    }

    public void setBookedSeatsTtl(Duration bookedSeatsTtl) {
        this.bookedSeatsTtl = bookedSeatsTtl;
    }
}
