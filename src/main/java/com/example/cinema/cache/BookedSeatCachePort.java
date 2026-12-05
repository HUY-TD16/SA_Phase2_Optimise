package com.example.cinema.cache;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Pure Java cache port for showtime booked seat IDs so booking business logic
 * remains decoupled from Redis/Spring Data implementations (ArchUnit safe).
 */
public interface BookedSeatCachePort {

    BookedSeatCachePort NO_OP = new BookedSeatCachePort() {
        @Override
        public Set<UUID> getOrLoad(UUID showtimeId, Supplier<Set<UUID>> dbLoader) {
            return dbLoader.get();
        }

        @Override
        public void onSeatsBooked(UUID showtimeId, Collection<UUID> seatIds) {
        }

        @Override
        public void onSeatsReleased(UUID showtimeId, Collection<UUID> seatIds) {
        }

        @Override
        public void evictShowtime(UUID showtimeId) {
        }
    };

    Set<UUID> getOrLoad(UUID showtimeId, Supplier<Set<UUID>> dbLoader);

    void onSeatsBooked(UUID showtimeId, Collection<UUID> seatIds);

    void onSeatsReleased(UUID showtimeId, Collection<UUID> seatIds);

    void evictShowtime(UUID showtimeId);
}
