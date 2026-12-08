package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.VersionedSeatAvailability;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * Caches pre-encoded auditorium JSON templates and version-tagged raw/GZIP seat-map responses
 * so hot {@code GET /api/v1/showtimes/{id}/seats} reads avoid allocating 24k+ DTO objects,
 * running Jackson reflection, and re-deflating large JSON payloads per request.
 */
final class SeatMapPayloadCache {

    private static final int MAX_LAYOUT_CACHE_WEIGHT_BYTES = 32 * 1024 * 1024;
    private static final int MAX_PAYLOAD_CACHE_WEIGHT_BYTES = 32 * 1024 * 1024;
    private static final byte[] EMPTY_JSON_ARRAY = "[]".getBytes(StandardCharsets.UTF_8);
    private static final byte[] STATUS_AVAILABLE_BYTES = "AVAILABLE\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] STATUS_BOOKED_BYTES = "BOOKED\"}".getBytes(StandardCharsets.UTF_8);
    private static final int STATUS_LENGTH_DELTA = STATUS_AVAILABLE_BYTES.length - STATUS_BOOKED_BYTES.length;
    private static final UUID SYNTHETIC_LAYOUT_KEY = new UUID(0L, 0L);

    private final Cache<UUID, SeatLayoutTemplate> layoutTemplates;
    private final Cache<UUID, SeatMapPayload> showtimePayloads;
    private final ConcurrentHashMap<UUID, Object> rebuildLocks = new ConcurrentHashMap<>();

    SeatMapPayloadCache() {
        this.layoutTemplates = Caffeine.newBuilder()
                .maximumWeight(MAX_LAYOUT_CACHE_WEIGHT_BYTES)
                .<UUID, SeatLayoutTemplate>weigher((ignored, template) -> template.estimatedWeight())
                .expireAfterAccess(Duration.ofMinutes(15))
                .build();
        this.showtimePayloads = Caffeine.newBuilder()
                .maximumWeight(MAX_PAYLOAD_CACHE_WEIGHT_BYTES)
                .<UUID, SeatMapPayload>weigher((ignored, payload) -> payload.estimatedWeight())
                .expireAfterWrite(Duration.ofSeconds(30))
                .build();
    }

    SeatMapPayload resolve(UUID showtimeId, BookingService bookingService) {
        if (showtimeId == null) {
            VersionedSeatAvailability availability = bookingService.getVersionedSeatAvailability(null);
            return new SeatMapPayload(-1L, renderJson(availability.seats(), availability.bookedSeatIds()));
        }

        long currentVersion = bookingService.currentBookedSeatsVersion(showtimeId);
        if (currentVersion > 0L) {
            SeatMapPayload cached = showtimePayloads.getIfPresent(showtimeId);
            if (cached != null && cached.version() == currentVersion) {
                return cached;
            }
        }

        Object lock = rebuildLocks.computeIfAbsent(showtimeId, ignored -> new Object());
        try {
            synchronized (lock) {
                long recheckVersion = bookingService.currentBookedSeatsVersion(showtimeId);
                if (recheckVersion > 0L) {
                    SeatMapPayload cached = showtimePayloads.getIfPresent(showtimeId);
                    if (cached != null && cached.version() == recheckVersion) {
                        return cached;
                    }
                }
                VersionedSeatAvailability availability = bookingService.getVersionedSeatAvailability(showtimeId);
                byte[] rawJson = renderJson(availability.seats(), availability.bookedSeatIds());
                SeatMapPayload built = new SeatMapPayload(availability.version(), rawJson);
                if (availability.version() > 0L) {
                    showtimePayloads.asMap().compute(showtimeId, (ignored, existing) -> {
                        if (existing != null && existing.version() >= built.version()) {
                            return existing;
                        }
                        return built;
                    });
                }
                return built;
            }
        } finally {
            rebuildLocks.remove(showtimeId, lock);
        }
    }

    byte[] renderJson(List<SeatSnapshot> seats, Set<UUID> bookedSeatIds) {
        if (seats == null || seats.isEmpty()) {
            return EMPTY_JSON_ARRAY;
        }
        UUID auditoriumId = seats.get(0).auditoriumId();
        UUID layoutKey = auditoriumId != null ? auditoriumId : SYNTHETIC_LAYOUT_KEY;
        SeatLayoutTemplate template = layoutTemplates.getIfPresent(layoutKey);
        if (template == null || !template.matches(seats)) {
            template = SeatLayoutTemplate.compile(seats);
            layoutTemplates.put(layoutKey, template);
        }
        return template.renderJson(bookedSeatIds);
    }

    static byte[] gzipBestSpeed(byte[] raw) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(128, raw.length / 6));
        try (GZIPOutputStream gzip = new GZIPOutputStream(baos) {
            {
                def.setLevel(Deflater.BEST_SPEED);
            }
        }) {
            gzip.write(raw);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to compress seat map payload", ex);
        }
        return baos.toByteArray();
    }

    static final class SeatMapPayload {

        private final long version;
        private final byte[] rawJson;
        private volatile byte[] gzipJson;

        SeatMapPayload(long version, byte[] rawJson) {
            this.version = version;
            this.rawJson = rawJson;
        }

        long version() {
            return version;
        }

        byte[] rawJson() {
            return rawJson;
        }

        byte[] getOrBuildGzip() {
            byte[] cached = gzipJson;
            if (cached != null) {
                return cached;
            }
            synchronized (this) {
                if (gzipJson == null) {
                    gzipJson = gzipBestSpeed(rawJson);
                }
                return gzipJson;
            }
        }

        int estimatedWeight() {
            byte[] gz = gzipJson;
            return Math.max(1, rawJson.length + (gz != null ? gz.length : 0));
        }
    }

    private static final class SeatLayoutTemplate {

        private final List<SeatSnapshot> sourceSeats;
        private final UUID[] seatIds;
        private final byte[][] prefixes;
        private final byte[] baseAvailableJson;
        private final int estimatedWeight;

        private SeatLayoutTemplate(
                List<SeatSnapshot> sourceSeats,
                UUID[] seatIds,
                byte[][] prefixes,
                byte[] baseAvailableJson,
                int estimatedWeight
        ) {
            this.sourceSeats = sourceSeats;
            this.seatIds = seatIds;
            this.prefixes = prefixes;
            this.baseAvailableJson = baseAvailableJson;
            this.estimatedWeight = estimatedWeight;
        }

        static SeatLayoutTemplate compile(List<SeatSnapshot> seats) {
            int n = seats.size();
            UUID[] seatIds = new UUID[n];
            byte[][] prefixes = new byte[n][];
            int totalAvailableLen = 1; // trailing ']'
            int prefixWeight = 0;

            StringBuilder sb = new StringBuilder(112);
            for (int i = 0; i < n; i++) {
                SeatSnapshot seat = seats.get(i);
                seatIds[i] = seat.seatId();
                sb.setLength(0);
                sb.append(i == 0 ? '[' : ',');
                sb.append("{\"id\":");
                appendNullableJsonString(sb, seat.seatId() != null ? seat.seatId().toString() : null);
                sb.append(",\"row\":");
                appendNullableJsonString(sb, seat.rowLabel());
                sb.append(",\"number\":").append(seat.seatNumber());
                sb.append(",\"type\":");
                appendNullableJsonString(sb, seat.type() != null ? seat.type().name() : null);
                sb.append(",\"status\":\"");
                byte[] prefix = sb.toString().getBytes(StandardCharsets.UTF_8);
                prefixes[i] = prefix;
                prefixWeight += prefix.length;
                totalAvailableLen += prefix.length + STATUS_AVAILABLE_BYTES.length;
            }

            byte[] baseAvailableJson = new byte[totalAvailableLen];
            int pos = 0;
            for (int i = 0; i < n; i++) {
                byte[] prefix = prefixes[i];
                System.arraycopy(prefix, 0, baseAvailableJson, pos, prefix.length);
                pos += prefix.length;
                System.arraycopy(STATUS_AVAILABLE_BYTES, 0, baseAvailableJson, pos, STATUS_AVAILABLE_BYTES.length);
                pos += STATUS_AVAILABLE_BYTES.length;
            }
            baseAvailableJson[pos] = ']';

            int weight = Math.max(1, prefixWeight + baseAvailableJson.length);
            return new SeatLayoutTemplate(seats, seatIds, prefixes, baseAvailableJson, weight);
        }

        boolean matches(List<SeatSnapshot> candidate) {
            return sourceSeats == candidate || (sourceSeats.size() == candidate.size() && Objects.equals(sourceSeats, candidate));
        }

        byte[] renderJson(Set<UUID> bookedSeatIds) {
            if (bookedSeatIds == null || bookedSeatIds.isEmpty()) {
                return baseAvailableJson;
            }
            int n = seatIds.length;
            boolean[] bookedFlags = new boolean[n];
            int bookedCount = 0;
            for (int i = 0; i < n; i++) {
                if (bookedSeatIds.contains(seatIds[i])) {
                    bookedFlags[i] = true;
                    bookedCount++;
                }
            }
            if (bookedCount == 0) {
                return baseAvailableJson;
            }

            byte[] out = new byte[baseAvailableJson.length - (bookedCount * STATUS_LENGTH_DELTA)];
            int pos = 0;
            for (int i = 0; i < n; i++) {
                byte[] prefix = prefixes[i];
                System.arraycopy(prefix, 0, out, pos, prefix.length);
                pos += prefix.length;
                byte[] statusBytes = bookedFlags[i] ? STATUS_BOOKED_BYTES : STATUS_AVAILABLE_BYTES;
                System.arraycopy(statusBytes, 0, out, pos, statusBytes.length);
                pos += statusBytes.length;
            }
            out[pos] = ']';
            return out;
        }

        int estimatedWeight() {
            return estimatedWeight;
        }

        private static void appendNullableJsonString(StringBuilder sb, String value) {
            if (value == null) {
                sb.append("null");
                return;
            }
            sb.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            sb.append('"');
        }
    }
}
