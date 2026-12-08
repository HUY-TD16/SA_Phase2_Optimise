package com.example.cinema.redis.stream;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Executes asynchronous background tasks triggered by booking events from Redis Streams:
 * structured audit logging, confirmation/cancellation notification dispatch, and loyalty point tracking.
 */
public class BookingBackgroundTaskProcessor {

    private static final Logger log = LoggerFactory.getLogger(BookingBackgroundTaskProcessor.class);
    private static final int MAX_RECENT_AUDITS = 500;
    private static final int POINTS_PER_SEAT = 10;

    private final ConcurrentLinkedDeque<BackgroundTaskRecord> recentRecords = new ConcurrentLinkedDeque<>();
    private final AtomicInteger recentSize = new AtomicInteger();
    private final ConcurrentHashMap<UUID, AtomicLong> bookingLoyaltyPoints = new ConcurrentHashMap<>();
    private final AtomicLong processedCount = new AtomicLong();
    private final Counter eventsProcessedCounter;

    public BookingBackgroundTaskProcessor(MeterRegistry meterRegistry) {
        this.eventsProcessedCounter = meterRegistry != null
                ? Counter.builder("cinema.stream.events.processed")
                        .description("Total booking background events processed from Redis Streams")
                        .register(meterRegistry)
                : null;
    }

    public BackgroundTaskRecord process(
            String streamRecordId,
            String eventType,
            UUID bookingId,
            UUID showtimeId,
            List<UUID> seatIds
    ) {
        int seatCount = seatIds == null ? 0 : seatIds.size();
        long pointsDelta = "BOOKING_CANCELLED".equals(eventType)
                ? -((long) seatCount * POINTS_PER_SEAT)
                : (long) seatCount * POINTS_PER_SEAT;
        bookingLoyaltyPoints.computeIfAbsent(bookingId, ignored -> new AtomicLong()).addAndGet(pointsDelta);

        String notificationAction = "BOOKING_CANCELLED".equals(eventType)
                ? "CANCELLATION_EMAIL_SENT"
                : "CONFIRMATION_EMAIL_SENT";

        BackgroundTaskRecord record = new BackgroundTaskRecord(
                streamRecordId,
                eventType,
                bookingId,
                showtimeId,
                seatCount,
                pointsDelta,
                notificationAction,
                Instant.now()
        );
        appendAuditRecord(record);
        processedCount.incrementAndGet();
        if (eventsProcessedCounter != null) {
            eventsProcessedCounter.increment();
        }
        log.debug("Processed background booking task: type={}, bookingId={}, showtimeId={}, seats={}, pointsDelta={}, action={}",
                eventType, bookingId, showtimeId, seatCount, pointsDelta, notificationAction);
        return record;
    }

    public long getProcessedCount() {
        return processedCount.get();
    }

    public long getLoyaltyPointsForBooking(UUID bookingId) {
        AtomicLong counter = bookingLoyaltyPoints.get(bookingId);
        return counter != null ? counter.get() : 0L;
    }

    public List<BackgroundTaskRecord> getRecentRecords() {
        return List.copyOf(recentRecords);
    }

    private void appendAuditRecord(BackgroundTaskRecord record) {
        recentRecords.addFirst(record);
        if (recentSize.incrementAndGet() > MAX_RECENT_AUDITS) {
            if (recentRecords.pollLast() != null) {
                recentSize.decrementAndGet();
            }
        }
    }

    public record BackgroundTaskRecord(
            String streamRecordId,
            String eventType,
            UUID bookingId,
            UUID showtimeId,
            int seatCount,
            long pointsDelta,
            String notificationAction,
            Instant processedAt
    ) {
    }
}
