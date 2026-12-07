package com.example.cinema.redis.stream;

import com.example.cinema.cache.AsyncBookingPort;
import com.example.cinema.redis.RedisCircuitBreaker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Produces booking domain events and spike-load booking requests onto Redis Streams,
 * with approximate MAXLEN trimming and circuit-breaker protection.
 */
public class BookingStreamProducer implements AsyncBookingPort {

    private static final Logger log = LoggerFactory.getLogger(BookingStreamProducer.class);

    private final StringRedisTemplate redisTemplate;
    private final RedisStreamProperties properties;
    private final RedisCircuitBreaker circuitBreaker;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Counter eventsPublishedCounter;
    private final Counter requestsEnqueuedCounter;

    public BookingStreamProducer(
            StringRedisTemplate redisTemplate,
            RedisStreamProperties properties,
            RedisCircuitBreaker circuitBreaker,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry
    ) {
        this(redisTemplate, properties, circuitBreaker, objectMapper, meterRegistry, Clock.systemUTC());
    }

    public BookingStreamProducer(
            StringRedisTemplate redisTemplate,
            RedisStreamProperties properties,
            RedisCircuitBreaker circuitBreaker,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.circuitBreaker = circuitBreaker;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.eventsPublishedCounter = meterRegistry != null
                ? Counter.builder("cinema.stream.events.published")
                        .description("Total booking events published to Redis Streams")
                        .register(meterRegistry)
                : null;
        this.requestsEnqueuedCounter = meterRegistry != null
                ? Counter.builder("cinema.stream.requests.enqueued")
                        .description("Total spike-load booking requests enqueued to Redis Streams")
                        .register(meterRegistry)
                : null;
    }

    public String publishBookingEvent(String eventType, UUID bookingId, UUID showtimeId, Collection<UUID> seatIds) {
        if (!properties.isEnabled()
                || bookingId == null
                || showtimeId == null
                || !circuitBreaker.isAvailable()) {
            return null;
        }
        String joinedSeats = seatIds == null
                ? ""
                : seatIds.stream().map(UUID::toString).collect(Collectors.joining(","));
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("eventType", eventType);
        payload.put("bookingId", bookingId.toString());
        payload.put("showtimeId", showtimeId.toString());
        payload.put("seatIds", joinedSeats);
        payload.put("occurredAt", clock.instant().toString());
        try {
            RecordId recordId = xaddTrimmed(properties.getEventsStreamKey(), payload);
            circuitBreaker.recordSuccess();
            if (eventsPublishedCounter != null) {
                eventsPublishedCounter.increment();
            }
            return recordId != null ? recordId.getValue() : null;
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("XADD booking-events", ex);
            return null;
        }
    }

    @Override
    public EnqueueResult enqueueBooking(UUID userId, UUID showtimeId, List<UUID> seatIds) {
        if (!properties.isEnabled() || !circuitBreaker.isAvailable()) {
            return EnqueueResult.unavailable();
        }
        UUID requestId = UUID.randomUUID();
        Instant now = clock.instant();
        List<UUID> sortedSeats = seatIds.stream().sorted().toList();
        AsyncBookingTicket initialTicket = new AsyncBookingTicket(
                requestId,
                userId,
                showtimeId,
                sortedSeats,
                TicketState.QUEUED,
                null,
                null,
                null,
                null,
                null,
                now
        );

        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("requestId", requestId.toString());
        payload.put("userId", userId.toString());
        payload.put("showtimeId", showtimeId.toString());
        payload.put("seatIds", sortedSeats.stream().map(UUID::toString).collect(Collectors.joining(",")));
        payload.put("queuedAt", now.toString());

        try {
            saveTicket(initialTicket);
            RecordId recordId = xaddTrimmed(properties.getRequestsStreamKey(), payload);
            circuitBreaker.recordSuccess();
            if (requestsEnqueuedCounter != null) {
                requestsEnqueuedCounter.increment();
            }
            return EnqueueResult.queued(requestId, recordId != null ? recordId.getValue() : "", now);
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("XADD booking-requests", ex);
            return EnqueueResult.unavailable();
        }
    }

    @Override
    public Optional<AsyncBookingTicket> findStatus(UUID requestId, UUID userId) {
        if (!properties.isEnabled() || requestId == null || userId == null || !circuitBreaker.isAvailable()) {
            return Optional.empty();
        }
        try {
            String raw = redisTemplate.opsForValue().get(statusKey(requestId));
            circuitBreaker.recordSuccess();
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            AsyncBookingTicket ticket = objectMapper.readValue(raw, AsyncBookingTicket.class);
            if (!userId.equals(ticket.userId())) {
                return Optional.empty();
            }
            return Optional.of(ticket);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to deserialize async booking ticket {}: {}", requestId, ex.getMessage());
            return Optional.empty();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("GET async-booking-status", ex);
            return Optional.empty();
        }
    }

    void saveTicket(AsyncBookingTicket ticket) {
        try {
            String json = objectMapper.writeValueAsString(ticket);
            redisTemplate.opsForValue().set(statusKey(ticket.requestId()), json, properties.getStatusTtl());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize async booking ticket", ex);
        }
    }

    void publishToDlq(String sourceStream, String recordId, Map<String, String> originalPayload, String reason) {
        if (!circuitBreaker.isAvailable()) {
            return;
        }
        Map<String, String> dlqPayload = new LinkedHashMap<>();
        dlqPayload.put("sourceStream", sourceStream);
        dlqPayload.put("sourceRecordId", recordId);
        dlqPayload.put("reason", reason == null ? "UNKNOWN" : reason);
        dlqPayload.put("failedAt", clock.instant().toString());
        if (originalPayload != null) {
            for (Map.Entry<String, String> entry : originalPayload.entrySet()) {
                dlqPayload.put("orig_" + entry.getKey(), entry.getValue());
            }
        }
        try {
            xaddTrimmed(properties.getDlqStreamKey(), dlqPayload);
            circuitBreaker.recordSuccess();
        } catch (RuntimeException ex) {
            circuitBreaker.recordFailure("XADD booking-dlq", ex);
        }
    }

    String statusKey(UUID requestId) {
        return properties.getStatusKeyPrefix() + ":" + requestId;
    }

    private RecordId xaddTrimmed(String streamKey, Map<String, String> payload) {
        RecordId recordId = redisTemplate.opsForStream().add(MapRecord.create(streamKey, payload));
        if (properties.getMaxStreamLength() > 0) {
            redisTemplate.opsForStream().trim(streamKey, properties.getMaxStreamLength(), true);
        }
        return recordId;
    }
}
