package com.example.cinema.redis.stream;

import com.example.cinema.shared.events.BookingCancelledEvent;
import com.example.cinema.shared.events.BookingCreatedEvent;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Forwards committed booking events to the Redis Streams background-task queue
 * without blocking HTTP responses or coupling booking write transactions to Redis.
 */
public class BookingStreamEventListener {

    private final BookingStreamProducer producer;

    public BookingStreamEventListener(BookingStreamProducer producer) {
        this.producer = producer;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingCreated(BookingCreatedEvent event) {
        producer.publishBookingEvent("BOOKING_CREATED", event.bookingId(), event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingCancelled(BookingCancelledEvent event) {
        producer.publishBookingEvent("BOOKING_CANCELLED", event.bookingId(), event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingModuleCreated(com.example.cinema.modules.booking.business.event.BookingCreatedEvent event) {
        producer.publishBookingEvent("BOOKING_CREATED", event.bookingId(), event.showtimeId(), event.seatIds());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onBookingModuleCancelled(com.example.cinema.modules.booking.business.event.BookingCancelledEvent event) {
        producer.publishBookingEvent("BOOKING_CANCELLED", event.bookingId(), event.showtimeId(), event.releasedSeatIds());
    }
}
