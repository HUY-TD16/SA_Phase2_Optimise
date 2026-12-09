package com.example.cinema.redis;

import com.example.cinema.cache.BookedSeatCachePort;
import com.example.cinema.cache.SeatHoldPort;
import com.example.cinema.shared.events.BookingCancelledEvent;
import com.example.cinema.shared.events.BookingCreatedEvent;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Listens to booking domain events published after commit (Zero-Conflict Rule #4)
 * so Redis booked-seat sets and atomic seat hold guards stay synchronized without
 * coupling booking write transactions directly to Redis.
 */
public class BookingSeatCacheEventListener {

    private final BookedSeatCachePort bookedSeatCache;
    private final SeatHoldPort seatHoldPort;

    public BookingSeatCacheEventListener(BookedSeatCachePort bookedSeatCache) {
        this(bookedSeatCache, SeatHoldPort.NO_OP);
    }

    public BookingSeatCacheEventListener(BookedSeatCachePort bookedSeatCache, SeatHoldPort seatHoldPort) {
        this.bookedSeatCache = bookedSeatCache != null ? bookedSeatCache : BookedSeatCachePort.NO_OP;
        this.seatHoldPort = seatHoldPort != null ? seatHoldPort : SeatHoldPort.NO_OP;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingCreated(BookingCreatedEvent event) {
        bookedSeatCache.onSeatsBooked(event.showtimeId(), event.seatIds());
        seatHoldPort.markSeatsBooked(event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingDomainCreated(com.example.cinema.modules.booking.business.event.BookingCreatedEvent event) {
        bookedSeatCache.onSeatsBooked(event.showtimeId(), event.seatIds());
        seatHoldPort.markSeatsBooked(event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingCancelled(BookingCancelledEvent event) {
        bookedSeatCache.onSeatsReleased(event.showtimeId(), event.seatIds());
        seatHoldPort.releaseBookedGuards(event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingDomainCancelled(com.example.cinema.modules.booking.business.event.BookingCancelledEvent event) {
        bookedSeatCache.onSeatsReleased(event.showtimeId(), event.releasedSeatIds());
        seatHoldPort.releaseBookedGuards(event.showtimeId(), event.releasedSeatIds());
    }
}
