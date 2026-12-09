package com.example.cinema.modules.booking.api;

import com.example.cinema.modules.booking.api.ShowtimeSeatController.SeatResponse;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.VersionedSeatAvailability;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatKind;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeatMapPayloadCacheTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rendersExactJacksonCompatibleJsonAndValidGzipAcrossBookedTransitions() throws Exception {
        SeatMapPayloadCache cache = new SeatMapPayloadCache();
        assertThat(new String(cache.renderJson(List.of(), Set.of()), StandardCharsets.UTF_8)).isEqualTo("[]");

        UUID roomId = UUID.randomUUID();
        List<SeatSnapshot> seats = new ArrayList<>();
        Set<UUID> booked = new HashSet<>();
        for (int i = 0; i < 250; i++) {
            UUID seatId = UUID.randomUUID();
            String row = i == 0 ? "A\"\\/\b\f\n\r\t\u0001" : "R" + (i / 25);
            SeatKind kind = (i % 4 == 0) ? SeatKind.VIP : SeatKind.STANDARD;
            seats.add(new SeatSnapshot(seatId, roomId, row, (i % 25) + 1, kind));
            if (i % 7 == 0) {
                booked.add(seatId);
            }
        }

        List<SeatResponse> expected = seats.stream()
                .map(s -> new SeatResponse(
                        s.seatId(),
                        s.rowLabel(),
                        s.seatNumber(),
                        s.type(),
                        booked.contains(s.seatId()) ? "BOOKED" : "AVAILABLE"))
                .toList();

        byte[] rendered = cache.renderJson(seats, booked);
        List<SeatResponse> parsed = objectMapper.readValue(rendered, new TypeReference<>() {});
        assertThat(parsed).isEqualTo(expected);

        byte[] gz = SeatMapPayloadCache.gzipBestSpeed(rendered);
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            assertThat(gis.readAllBytes()).isEqualTo(rendered);
        }

        byte[] allAvailable = cache.renderJson(seats, Set.of());
        List<SeatResponse> parsedAvailable = objectMapper.readValue(allAvailable, new TypeReference<>() {});
        assertThat(parsedAvailable).allSatisfy(s -> assertThat(s.status()).isEqualTo("AVAILABLE"));
        assertThat(allAvailable.length).isEqualTo(rendered.length + booked.size() * 3);
    }

    @Test
    void cachesPayloadsByRedisVersionCoalescesRebuildsAndBypassesNegativeVersion() throws Exception {
        SeatMapPayloadCache cache = new SeatMapPayloadCache();
        BookingService bookingService = Mockito.mock(BookingService.class);
        UUID showtimeId = UUID.randomUUID();
        UUID roomId = UUID.randomUUID();
        UUID seat1 = UUID.randomUUID();
        UUID seat2 = UUID.randomUUID();
        List<SeatSnapshot> seats = List.of(
                new SeatSnapshot(seat1, roomId, "A", 1, SeatKind.STANDARD),
                new SeatSnapshot(seat2, roomId, "A", 2, SeatKind.VIP)
        );

        AtomicLong version = new AtomicLong(10L);
        AtomicInteger loads = new AtomicInteger();
        when(bookingService.currentBookedSeatsVersion(showtimeId)).thenAnswer(inv -> version.get());
        when(bookingService.getVersionedSeatAvailability(showtimeId)).thenAnswer(inv -> {
            loads.incrementAndGet();
            long v = version.get();
            Set<UUID> booked = v >= 11L ? Set.of(seat1) : Set.of();
            return new VersionedSeatAvailability(seats, booked, v);
        });

        // 16 threads race on cold version 10 -> coalesced to 1 rebuild
        int threads = 16;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<SeatMapPayloadCache.SeatMapPayload>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return cache.resolve(showtimeId, bookingService);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            SeatMapPayloadCache.SeatMapPayload first = futures.get(0).get(5, TimeUnit.SECONDS);
            for (Future<SeatMapPayloadCache.SeatMapPayload> f : futures) {
                assertThat(f.get(5, TimeUnit.SECONDS).rawJson()).isSameAs(first.rawJson());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(loads.get()).isEqualTo(1);

        // Version bumps to 11 -> invalidates previous payload immediately
        version.set(11L);
        SeatMapPayloadCache.SeatMapPayload updated = cache.resolve(showtimeId, bookingService);
        assertThat(loads.get()).isEqualTo(2);
        List<SeatResponse> updatedParsed = objectMapper.readValue(updated.rawJson(), new TypeReference<>() {});
        assertThat(updatedParsed.get(0).status()).isEqualTo("BOOKED");
        assertThat(updatedParsed.get(1).status()).isEqualTo("AVAILABLE");

        // Negative version (Redis L2 disabled or unavailable) must always bypass payload cache
        version.set(-1L);
        cache.resolve(showtimeId, bookingService);
        cache.resolve(showtimeId, bookingService);
        verify(bookingService, times(4)).getVersionedSeatAvailability(showtimeId);
    }

    @Test
    void handlesConcurrentVirtualThreadReadsWithGzipAndVersionUpdatesWithoutConvoyOrPinning() throws Exception {
        SeatMapPayloadCache cache = new SeatMapPayloadCache();
        BookingService bookingService = Mockito.mock(BookingService.class);
        UUID showtimeId = UUID.randomUUID();
        UUID roomId = UUID.randomUUID();
        int seatCount = 4000;
        List<SeatSnapshot> seats = new ArrayList<>(seatCount);
        for (int i = 0; i < seatCount; i++) {
            seats.add(new SeatSnapshot(
                    UUID.randomUUID(),
                    roomId,
                    "R" + (i / 40),
                    (i % 40) + 1,
                    i % 5 == 0 ? SeatKind.VIP : SeatKind.STANDARD));
        }

        AtomicLong version = new AtomicLong(1L);
        AtomicInteger loads = new AtomicInteger();
        when(bookingService.currentBookedSeatsVersion(showtimeId)).thenAnswer(inv -> version.get());
        when(bookingService.getVersionedSeatAvailability(showtimeId)).thenAnswer(inv -> {
            loads.incrementAndGet();
            long v = version.get();
            Set<UUID> booked = Set.of(seats.get((int) (v % seatCount)).seatId());
            return new VersionedSeatAvailability(seats, booked, v);
        });

        int virtualThreads = 128;
        int readsPerThread = 4;
        CountDownLatch ready = new CountDownLatch(virtualThreads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean mutating = new AtomicBoolean(true);

        Thread mutator = Thread.ofPlatform().daemon(true).start(() -> {
            try {
                start.await(5, TimeUnit.SECONDS);
                while (mutating.get()) {
                    Thread.sleep(5L);
                    version.incrementAndGet();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });

        try (ExecutorService vPool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Void>> futures = new ArrayList<>(virtualThreads);
            for (int t = 0; t < virtualThreads; t++) {
                futures.add(vPool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    for (int r = 0; r < readsPerThread; r++) {
                        long minExpectedVersion = version.get();
                        SeatMapPayloadCache.SeatMapPayload payload = cache.resolve(showtimeId, bookingService, true);
                        assertThat(payload.version()).isGreaterThanOrEqualTo(minExpectedVersion);
                        byte[] gz = payload.getOrBuildGzip();
                        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz))) {
                            byte[] inflated = gis.readAllBytes();
                            assertThat(inflated).isEqualTo(payload.rawJson());
                        }
                    }
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Void> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            mutating.set(false);
            mutator.interrupt();
            mutator.join(2000L);
        }

        int totalReads = virtualThreads * readsPerThread;
        assertThat(loads.get()).isGreaterThanOrEqualTo(1).isLessThan(totalReads / 2);
    }
}
