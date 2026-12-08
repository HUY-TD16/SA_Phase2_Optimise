package com.example.cinema.unit.booking;

import com.example.cinema.modules.booking.business.BookingIdempotencyRecord;
import com.example.cinema.modules.booking.business.BookingIdempotencyRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class FakeBookingIdempotencyRepository implements BookingIdempotencyRepository {

    private record Key(UUID userId, String idempotencyKey) {}

    private record Entry(String requestHash, UUID bookingId, int responseStatus, Instant expiresAt) {}

    private final Map<Key, Entry> store = new HashMap<>();
    private int interactionCount = 0;

    @Override
    public synchronized boolean tryClaim(
            UUID userId,
            String idempotencyKey,
            String requestHash,
            int responseStatus,
            Instant createdAt,
            Instant expiresAt
    ) {
        interactionCount++;
        Key key = new Key(userId, idempotencyKey);
        Entry existing = store.get(key);
        if (existing != null && existing.expiresAt().isAfter(createdAt)) {
            return false;
        }
        store.put(key, new Entry(requestHash, null, responseStatus, expiresAt));
        return true;
    }

    @Override
    public synchronized Optional<BookingIdempotencyRecord> find(UUID userId, String idempotencyKey) {
        interactionCount++;
        Entry entry = store.get(new Key(userId, idempotencyKey));
        if (entry == null) {
            return Optional.empty();
        }
        return Optional.of(new BookingIdempotencyRecord(
                entry.requestHash(),
                entry.bookingId(),
                entry.responseStatus()
        ));
    }

    @Override
    public synchronized void complete(UUID userId, String idempotencyKey, UUID bookingId, int responseStatus) {
        interactionCount++;
        Key key = new Key(userId, idempotencyKey);
        Entry current = store.get(key);
        if (current != null) {
            store.put(key, new Entry(current.requestHash(), bookingId, responseStatus, current.expiresAt()));
        }
    }

    public synchronized int getInteractionCount() {
        return interactionCount;
    }

    public synchronized int size() {
        return store.size();
    }
}
