package com.example.cinema.modules.theater.data;

import com.example.cinema.cache.CacheNames;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatRepository;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi.SeatSnapshot;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(name = "cinema.theater.enabled", havingValue = "true", matchIfMissing = true)
class SeatRepositoryAdapter implements SeatRepository {

    private final SeatJpaRepository seatRepository;

    SeatRepositoryAdapter(SeatJpaRepository seatRepository) {
        this.seatRepository = seatRepository;
    }

    @Override
    public List<Seat> saveAll(List<Seat> seats) {
        return seatRepository.saveAll(seats.stream().map(TheaterDataMapper::toEntity).toList()).stream()
                .map(TheaterDataMapper::toBusiness)
                .toList();
    }

    @Override
    public List<Seat> findByAuditoriumId(UUID auditoriumId) {
        return seatRepository.findAllByAuditoriumIdOrderByRowLabelAscSeatNumberAsc(auditoriumId).stream()
                .map(TheaterDataMapper::toBusiness)
                .toList();
    }

    @Override
    public Map<UUID, List<Seat>> findByAuditoriumIds(Collection<UUID> auditoriumIds) {
        if (auditoriumIds == null || auditoriumIds.isEmpty()) {
            return Map.of();
        }
        List<Seat> allSeats = seatRepository.findAllSeatsByAuditoriumIdIn(auditoriumIds);
        Map<UUID, List<Seat>> grouped = new LinkedHashMap<>();
        for (int i = 0; i < allSeats.size(); i++) {
            Seat seat = allSeats.get(i);
            grouped.computeIfAbsent(seat.auditoriumId(), key -> new ArrayList<>()).add(seat);
        }
        return grouped;
    }

    @Override
    public Map<UUID, Integer> countByAuditoriumIds(Collection<UUID> auditoriumIds) {
        if (auditoriumIds == null || auditoriumIds.isEmpty()) {
            return Map.of();
        }
        List<Object[]> rows = seatRepository.countSeatsByAuditoriumIdIn(auditoriumIds);
        Map<UUID, Integer> counts = new LinkedHashMap<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Object[] row = rows.get(i);
            UUID auditoriumId = (UUID) row[0];
            int count = ((Number) row[1]).intValue();
            counts.put(auditoriumId, count);
        }
        return counts;
    }

    @Override
    @Cacheable(
            cacheNames = CacheNames.AUDITORIUM_SEAT_LAYOUT,
            key = "#auditoriumId",
            condition = "#auditoriumId != null",
            sync = true
    )
    public List<SeatSnapshot> findSeatSnapshotsByAuditoriumId(UUID auditoriumId) {
        return seatRepository.findSeatSnapshotsByAuditoriumId(auditoriumId);
    }

    @Override
    public List<Seat> findByIds(List<UUID> seatIds) {
        if (seatIds == null || seatIds.isEmpty()) {
            return List.of();
        }
        return seatRepository.findAllByIdIn(seatIds).stream()
                .map(TheaterDataMapper::toBusiness)
                .toList();
    }
}
