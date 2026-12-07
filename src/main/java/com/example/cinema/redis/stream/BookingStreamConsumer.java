package com.example.cinema.redis.stream;

import com.example.cinema.cache.AsyncBookingPort.AsyncBookingTicket;
import com.example.cinema.cache.AsyncBookingPort.TicketState;
import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.SeatAlreadyBookedException;
import com.example.cinema.modules.theater.business.ShowtimeNotFoundException;
import com.example.cinema.redis.RedisCircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Consumer-group worker polling Redis Streams for:
 * <ol>
 *   <li>Background tasks ({@code cinema:stream:booking-events}): audit logs, confirmation emails, loyalty points.</li>
 *   <li>Spike-load booking intake ({@code cinema:stream:booking-requests}): smooth batch execution into PostgreSQL.</li>
 * </ol>
 * Uses non-blocking {@code XREADGROUP} batches with bounded retries and Dead-Letter Stream fallback.
 */
public class BookingStreamConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(BookingStreamConsumer.class);

    private final StringRedisTemplate redisTemplate;
    private final RedisStreamProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final BookingStreamProducer producer;
    private final BookingBackgroundTaskProcessor backgroundProcessor;
    private final ObjectProvider<BookingService> bookingServiceProvider;
    private final Clock clock;
    private final String consumerName;
    private final Counter requestsCompletedCounter;
    private final Counter requestsFailedCounter;
    private final Counter dlqCounter;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean eventsGroupReady = new AtomicBoolean(false);
    private final AtomicBoolean requestsGroupReady = new AtomicBoolean(false);
    private final ConcurrentHashMap<String, AtomicInteger> deliveryAttempts = new ConcurrentHashMap<>();

    private ScheduledExecutorService scheduler;

    public BookingStreamConsumer(
            StringRedisTemplate redisTemplate,
            RedisStreamProperties properties,
            RedisCircuitBreaker circuitBreaker,
            BookingStreamProducer producer,
            BookingBackgroundTaskProcessor backgroundProcessor,
            ObjectProvider<BookingService> bookingServiceProvider,
            MeterRegistry meterRegistry
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.producer = producer;
        this.backgroundProcessor = backgroundProcessor;
        this.bookingServiceProvider = bookingServiceProvider;
        this.clock = Clock.systemUTC();
        this.consumerName = "worker-" + UUID.randomUUID().toString().substring(0, 8);
        this.requestsCompletedCounter = meterRegistry != null
                ? Counter.builder("cinema.stream.requests.completed")
                        .description("Total async booking requests completed by stream consumer")
                        .register(meterRegistry)
                : null;
        this.requestsFailedCounter = meterRegistry != null
                ? Counter.builder("cinema.stream.requests.failed")
                        .description("Total async booking requests failed with business errors")
                        .register(meterRegistry)
                : null;
        this.dlqCounter = meterRegistry != null
                ? Counter.builder("cinema.stream.dlq.published")
                        .description("Total messages routed to dead-letter stream")
                        .register(meterRegistry)
                : null;
    }

    @Override
    public void start() {
        if (!properties.isEnabled() || !running.compareAndSet(false, true)) {
            return;
        }
        long pollMs = Math.max(25L, properties.getPollInterval().toMillis());
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "redis-stream-worker");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::pollOnceSafe, pollMs, pollMs, TimeUnit.MILLISECONDS);
        log.info("Started Redis Streams consumer '{}' (group='{}', poll={}ms, batch={})",
                consumerName, properties.getConsumerGroup(), pollMs, properties.getPollBatchSize());
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
            try {
                scheduler.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            scheduler = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 10;
    }

    public void pollOnceSafe() {
        if (!running.get() || !circuitBreaker.isAvailable()) {
            return;
        }
        try {
            pollEventsStream();
            pollRequestsStream();
        } catch (RuntimeException ex) {
            if (isNoGroupError(ex)) {
                eventsGroupReady.set(false);
                requestsGroupReady.set(false);
                return;
            }
            circuitBreaker.recordFailure("XREADGROUP poll", ex);
        }
    }

    private void pollEventsStream() {
        ensureGroup(properties.getEventsStreamKey(), eventsGroupReady);
        List<MapRecord<String, Object, Object>> records = readBatch(properties.getEventsStreamKey());
        if (records == null || records.isEmpty()) {
            return;
        }
        for (MapRecord<String, Object, Object> record : records) {
            processEventRecord(record);
        }
    }

    private void pollRequestsStream() {
        BookingService bookingService = bookingServiceProvider.getIfAvailable();
        if (bookingService == null) {
            return;
        }
        ensureGroup(properties.getRequestsStreamKey(), requestsGroupReady);
        List<MapRecord<String, Object, Object>> records = readBatch(properties.getRequestsStreamKey());
        if (records == null || records.isEmpty()) {
            return;
        }
        for (MapRecord<String, Object, Object> record : records) {
            processRequestRecord(record, bookingService);
        }
    }

    private void processEventRecord(MapRecord<String, Object, Object> record) {
        String recordId = record.getId().getValue();
        Map<String, String> fields = toStringMap(record.getValue());
        try {
            String eventType = fields.getOrDefault("eventType", "BOOKING_CREATED");
            UUID bookingId = UUID.fromString(fields.get("bookingId"));
            UUID showtimeId = UUID.fromString(fields.get("showtimeId"));
            List<UUID> seatIds = parseSeatIds(fields.get("seatIds"));
            backgroundProcessor.process(recordId, eventType, bookingId, showtimeId, seatIds);
            acknowledge(properties.getEventsStreamKey(), record);
            deliveryAttempts.remove(recordId);
        } catch (RuntimeException ex) {
            handleFailure(properties.getEventsStreamKey(), record, fields, ex);
        }
    }

    private void processRequestRecord(MapRecord<String, Object, Object> record, BookingService bookingService) {
        String recordId = record.getId().getValue();
        Map<String, String> fields = toStringMap(record.getValue());
        UUID requestId;
        UUID userId;
        UUID showtimeId;
        List<UUID> seatIds;
        try {
            requestId = UUID.fromString(fields.get("requestId"));
            userId = UUID.fromString(fields.get("userId"));
            showtimeId = UUID.fromString(fields.get("showtimeId"));
            seatIds = parseSeatIds(fields.get("seatIds"));
        } catch (RuntimeException parseEx) {
            routeToDlq(properties.getRequestsStreamKey(), record, fields, "INVALID_PAYLOAD: " + parseEx.getMessage());
            return;
        }

        try {
            Booking created = bookingService.createBooking(userId, showtimeId, seatIds);
            producer.saveTicket(new AsyncBookingTicket(
                    requestId,
                    userId,
                    showtimeId,
                    seatIds,
                    TicketState.COMPLETED,
                    created.getBookingId(),
                    created.getBookingCode(),
                    created.getTotalAmount(),
                    null,
                    null,
                    clock.instant()
            ));
            acknowledge(properties.getRequestsStreamKey(), record);
            deliveryAttempts.remove(recordId);
            if (requestsCompletedCounter != null) {
                requestsCompletedCounter.increment();
            }
        } catch (SeatAlreadyBookedException ex) {
            recordTerminalFailure(requestId, userId, showtimeId, seatIds, "SEAT_ALREADY_BOOKED", ex.getMessage(), record);
        } catch (ShowtimeNotFoundException ex) {
            recordTerminalFailure(requestId, userId, showtimeId, seatIds, "SHOWTIME_NOT_FOUND", ex.getMessage(), record);
        } catch (IllegalArgumentException ex) {
            recordTerminalFailure(requestId, userId, showtimeId, seatIds, "VALIDATION_ERROR", ex.getMessage(), record);
        } catch (RuntimeException ex) {
            int attempts = deliveryAttempts.computeIfAbsent(recordId, ignored -> new AtomicInteger()).incrementAndGet();
            if (attempts >= Math.max(1, properties.getMaxDeliveryAttempts())) {
                producer.saveTicket(new AsyncBookingTicket(
                        requestId,
                        userId,
                        showtimeId,
                        seatIds,
                        TicketState.FAILED,
                        null,
                        null,
                        null,
                        "INTERNAL_ERROR",
                        "Failed after maximum retries",
                        clock.instant()
                ));
                routeToDlq(properties.getRequestsStreamKey(), record, fields, ex.getClass().getSimpleName() + ": " + ex.getMessage());
                deliveryAttempts.remove(recordId);
            } else {
                log.warn("Transient failure processing async booking {} (attempt {}/{}): {}",
                        requestId, attempts, properties.getMaxDeliveryAttempts(), ex.getMessage());
            }
        }
    }

    private void recordTerminalFailure(
            UUID requestId,
            UUID userId,
            UUID showtimeId,
            List<UUID> seatIds,
            String errorCode,
            String errorMessage,
            MapRecord<String, Object, Object> record
    ) {
        producer.saveTicket(new AsyncBookingTicket(
                requestId,
                userId,
                showtimeId,
                seatIds,
                TicketState.FAILED,
                null,
                null,
                null,
                errorCode,
                errorMessage,
                clock.instant()
        ));
        acknowledge(properties.getRequestsStreamKey(), record);
        deliveryAttempts.remove(record.getId().getValue());
        if (requestsFailedCounter != null) {
            requestsFailedCounter.increment();
        }
    }

    private void handleFailure(
            String streamKey,
            MapRecord<String, Object, Object> record,
            Map<String, String> fields,
            RuntimeException ex
    ) {
        String recordId = record.getId().getValue();
        int attempts = deliveryAttempts.computeIfAbsent(recordId, ignored -> new AtomicInteger()).incrementAndGet();
        if (attempts >= Math.max(1, properties.getMaxDeliveryAttempts())) {
            routeToDlq(streamKey, record, fields, ex.getClass().getSimpleName() + ": " + ex.getMessage());
            deliveryAttempts.remove(recordId);
        } else {
            log.warn("Failed processing stream record {} from {} (attempt {}/{}): {}",
                    recordId, streamKey, attempts, properties.getMaxDeliveryAttempts(), ex.getMessage());
        }
    }

    private void routeToDlq(
            String sourceStream,
            MapRecord<String, Object, Object> record,
            Map<String, String> fields,
            String reason
    ) {
        producer.publishToDlq(sourceStream, record.getId().getValue(), fields, reason);
        acknowledge(sourceStream, record);
        if (dlqCounter != null) {
            dlqCounter.increment();
        }
    }

    private void ensureGroup(String streamKey, AtomicBoolean readyFlag) {
        if (readyFlag.get()) {
            return;
        }
        try {
            redisTemplate.opsForStream().createGroup(streamKey, ReadOffset.from("0-0"), properties.getConsumerGroup());
            circuitBreaker.recordSuccess();
            readyFlag.set(true);
        } catch (RuntimeException ex) {
            if (isBusyGroupError(ex)) {
                circuitBreaker.recordSuccess();
                readyFlag.set(true);
                return;
            }
            throw ex;
        }
    }

    private List<MapRecord<String, Object, Object>> readBatch(String streamKey) {
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                Consumer.from(properties.getConsumerGroup(), consumerName),
                StreamReadOptions.empty().count(Math.max(1, properties.getPollBatchSize())),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed())
        );
        circuitBreaker.recordSuccess();
        return records;
    }

    private void acknowledge(String streamKey, MapRecord<String, Object, Object> record) {
        redisTemplate.opsForStream().acknowledge(streamKey, properties.getConsumerGroup(), record.getId());
    }

    private static Map<String, String> toStringMap(Map<Object, Object> raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw != null) {
            for (Map.Entry<Object, Object> entry : raw.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    map.put(entry.getKey().toString(), entry.getValue().toString());
                }
            }
        }
        return map;
    }

    private static List<UUID> parseSeatIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(UUID::fromString)
                .toList();
    }

    private static boolean isBusyGroupError(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur.getMessage() != null && cur.getMessage().contains("BUSYGROUP")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNoGroupError(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur.getMessage() != null && cur.getMessage().contains("NOGROUP")) {
                return true;
            }
        }
        return false;
    }
}
