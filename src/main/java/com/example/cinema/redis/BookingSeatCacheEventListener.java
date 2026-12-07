package com.example.cinema.redis;

import com.example.cinema.cache.BookedSeatCachePort;
import com.example.cinema.shared.events.BookingCancelledEvent;
import com.example.cinema.shared.events.BookingCreatedEvent;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Listens to booking domain events published after commit (Zero-Conflict Rule #4)
 * so Redis booked-seat sets stay synchronized without coupling TV1 write transactions to Redis.
 */
public class BookingSeatCacheEventListener {

    private final BookedSeatCachePort bookedSeatCache;

    public BookingSeatCacheEventListener(BookedSeatCachePort bookedSeatCache) {
        this.bookedSeatCache = bookedSeatCache;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingCreated(BookingCreatedEvent event) {
        bookedSeatCache.onSeatsBooked(event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingCancelled(BookingCancelledEvent event) {
        bookedSeatCache.onSeatsReleased(event.showtimeId(), event.seatIds());
    }
}
