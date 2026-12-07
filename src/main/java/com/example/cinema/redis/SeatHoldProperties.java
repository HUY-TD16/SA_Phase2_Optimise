package com.example.cinema.redis;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cinema.seat-hold")
public class SeatHoldProperties {

    private boolean enabled = true;
    private String keyPrefix = "showtime";
    private Duration ttl = Duration.ofSeconds(300);
    private Duration bookingLockTtl = Duration.ofSeconds(15);
    private Duration bookedGuardTtl = Duration.ofSeconds(60);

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

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public Duration getBookingLockTtl() {
        return bookingLockTtl;
    }

    public void setBookingLockTtl(Duration bookingLockTtl) {
        this.bookingLockTtl = bookingLockTtl;
    }

    public Duration getBookedGuardTtl() {
        return bookedGuardTtl;
    }

    public void setBookedGuardTtl(Duration bookedGuardTtl) {
        this.bookedGuardTtl = bookedGuardTtl;
    }
}
