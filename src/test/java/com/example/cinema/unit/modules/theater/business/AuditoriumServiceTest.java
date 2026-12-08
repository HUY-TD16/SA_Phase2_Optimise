package com.example.cinema.unit.modules.theater.business;

import com.example.cinema.modules.theater.business.Auditorium;
import com.example.cinema.modules.theater.business.AuditoriumRepository;
import com.example.cinema.modules.theater.business.AuditoriumService;
import com.example.cinema.modules.theater.business.CreateAuditoriumCommand;
import com.example.cinema.modules.theater.business.DuplicateSeatPositionException;
import com.example.cinema.modules.theater.business.Seat;
import com.example.cinema.modules.theater.business.SeatRepository;
import com.example.cinema.modules.theater.business.SeatType;
import com.example.cinema.modules.theater.business.ShowtimeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditoriumServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-01T10:00:00Z");

    @Mock
    private AuditoriumRepository auditoriumRepository;

    @Mock
    private SeatRepository seatRepository;

    @Mock
    private ShowtimeRepository showtimeRepository;

    private AuditoriumService service;

    @BeforeEach
    void setUp() {
        service = new AuditoriumService(
                auditoriumRepository,
                seatRepository,
                showtimeRepository,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsAuditoriumAndExpandsSeatLayout() {
        when(auditoriumRepository.existsByName(any())).thenReturn(false);
        when(auditoriumRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(seatRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));
        Auditorium auditorium = service.create(new CreateAuditoriumCommand(
                "  Room 01  ",
                List.of(
                        new CreateAuditoriumCommand.SeatDefinition("a", 1, 2, SeatType.STANDARD),
                        new CreateAuditoriumCommand.SeatDefinition("B", 1, 1, SeatType.VIP))));

        assertThat(auditorium.name()).isEqualTo("Room 01");
        assertThat(auditorium.status()).isEqualTo(com.example.cinema.modules.theater.business.AuditoriumStatus.ACTIVE);

        ArgumentCaptor<List<Seat>> seats = ArgumentCaptor.forClass(List.class);
        verify(seatRepository).saveAll(seats.capture());
        assertThat(seats.getValue()).extracting(Seat::rowLabel).containsExactly("A", "A", "B");
        assertThat(seats.getValue()).extracting(Seat::seatNumber).containsExactly(1, 2, 1);
        assertThat(seats.getValue()).extracting(Seat::type)
                .containsExactly(SeatType.STANDARD, SeatType.STANDARD, SeatType.VIP);
    }

    @Test
    void softDeleteMarksAuditoriumInactiveWhenNoFutureShowtimeExists() {
        Auditorium auditorium = new Auditorium(
                java.util.UUID.randomUUID(),
                "Room 01",
                com.example.cinema.modules.theater.business.AuditoriumStatus.ACTIVE,
                null,
                NOW,
                NOW);
        when(auditoriumRepository.findByIdForUpdate(auditorium.id())).thenReturn(Optional.of(auditorium));
        when(showtimeRepository.existsFutureByAuditoriumId(auditorium.id(), NOW)).thenReturn(false);
        when(auditoriumRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.softDelete(auditorium.id());

        ArgumentCaptor<Auditorium> saved = ArgumentCaptor.forClass(Auditorium.class);
        verify(auditoriumRepository).save(saved.capture());
        assertThat(saved.getValue().status()).isEqualTo(com.example.cinema.modules.theater.business.AuditoriumStatus.INACTIVE);
        assertThat(saved.getValue().deletedAt()).isEqualTo(NOW);
    }

    @Test
    void rejectsOverlappingSeatDefinitions() {
        when(auditoriumRepository.existsByName(any())).thenReturn(false);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(new CreateAuditoriumCommand(
                "Room 01",
                List.of(
                        new CreateAuditoriumCommand.SeatDefinition("A", 1, 3, SeatType.STANDARD),
                        new CreateAuditoriumCommand.SeatDefinition("a", 3, 4, SeatType.VIP)))))
                .isInstanceOf(DuplicateSeatPositionException.class);
    }

    @Test
    void rejectsEmptyLayoutAndInvalidRanges() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new CreateAuditoriumCommand("Room", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                new CreateAuditoriumCommand.SeatDefinition(" ", 1, 2, SeatType.STANDARD))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                new CreateAuditoriumCommand.SeatDefinition("A", 0, 2, SeatType.STANDARD))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                new CreateAuditoriumCommand.SeatDefinition("A", 2, 1, SeatType.STANDARD))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsDuplicateNameBeforeSaving() {
        when(auditoriumRepository.existsByName("Room")).thenReturn(true);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(new CreateAuditoriumCommand(
                " Room ", List.of(new CreateAuditoriumCommand.SeatDefinition("A", 1, 1, SeatType.STANDARD)))))
                .isInstanceOf(com.example.cinema.modules.theater.business.AuditoriumNameAlreadyExistsException.class);
        org.mockito.Mockito.verify(auditoriumRepository, org.mockito.Mockito.never()).save(any());
        org.mockito.Mockito.verifyNoInteractions(seatRepository);
    }

    @Test
    void refusesToDeleteRoomWithFutureScheduledShowtimes() {
        var id = java.util.UUID.randomUUID();
        when(auditoriumRepository.findByIdForUpdate(id)).thenReturn(Optional.of(new Auditorium(
                id, "Room", com.example.cinema.modules.theater.business.AuditoriumStatus.ACTIVE, null, NOW, NOW)));
        when(showtimeRepository.existsFutureByAuditoriumId(id, NOW)).thenReturn(true);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.softDelete(id))
                .isInstanceOf(com.example.cinema.modules.theater.business.AuditoriumHasFutureShowtimesException.class);
        org.mockito.Mockito.verify(auditoriumRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void findActivePageBatchesSeatLookupAndValidatesPaginationBounds() {
        var room1 = new Auditorium(java.util.UUID.randomUUID(), "Room 01",
                com.example.cinema.modules.theater.business.AuditoriumStatus.ACTIVE, null, NOW, NOW);
        var room2 = new Auditorium(java.util.UUID.randomUUID(), "Room 02",
                com.example.cinema.modules.theater.business.AuditoriumStatus.ACTIVE, null, NOW, NOW);
        var seat1 = new Seat(java.util.UUID.randomUUID(), room1.id(), "A", 1, SeatType.STANDARD);
        var seat2 = new Seat(java.util.UUID.randomUUID(), room2.id(), "B", 1, SeatType.VIP);

        when(auditoriumRepository.findActive(0, 10))
                .thenReturn(new com.example.cinema.modules.theater.business.AuditoriumSlice(List.of(room1, room2), 2, 1));
        when(seatRepository.findByAuditoriumIds(List.of(room1.id(), room2.id())))
                .thenReturn(java.util.Map.of(room1.id(), List.of(seat1), room2.id(), List.of(seat2)));

        var page = service.findActivePage(0, 10);

        assertThat(page.page()).isEqualTo(0);
        assertThat(page.size()).isEqualTo(10);
        assertThat(page.totalElements()).isEqualTo(2);
        assertThat(page.totalPages()).isEqualTo(1);
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).seats()).containsExactly(seat1);
        assertThat(page.items().get(1).seats()).containsExactly(seat2);
        verify(seatRepository).findByAuditoriumIds(List.of(room1.id(), room2.id()));
        org.mockito.Mockito.verify(seatRepository, org.mockito.Mockito.never()).findByAuditoriumId(any());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.findActivePage(-1, 10))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.findActivePage(0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.findActivePage(0, AuditoriumService.MAX_PAGE_SIZE + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void findActiveSummaryPageUsesAggregateSeatCountsAndDetailLoadsFullSeats() {
        var room1 = new Auditorium(java.util.UUID.randomUUID(), "Room 01",
                com.example.cinema.modules.theater.business.AuditoriumStatus.ACTIVE, null, NOW, NOW);
        var seat1 = new Seat(java.util.UUID.randomUUID(), room1.id(), "A", 1, SeatType.STANDARD);

        when(auditoriumRepository.findActive(0, 10))
                .thenReturn(new com.example.cinema.modules.theater.business.AuditoriumSlice(List.of(room1), 1, 1));
        when(seatRepository.countByAuditoriumIds(List.of(room1.id())))
                .thenReturn(java.util.Map.of(room1.id(), 240));

        var summaryPage = service.findActiveSummaryPage(0, 10);
        assertThat(summaryPage.items()).hasSize(1);
        assertThat(summaryPage.items().get(0).seatCount()).isEqualTo(240);
        assertThat(summaryPage.items().get(0).seats()).isEmpty();
        verify(seatRepository).countByAuditoriumIds(List.of(room1.id()));
        org.mockito.Mockito.verify(seatRepository, org.mockito.Mockito.never()).findByAuditoriumIds(any());

        when(auditoriumRepository.findById(room1.id())).thenReturn(Optional.of(room1));
        when(seatRepository.findByAuditoriumId(room1.id())).thenReturn(List.of(seat1));

        var detail = service.findActiveDetail(room1.id());
        assertThat(detail.seatCount()).isEqualTo(1);
        assertThat(detail.seats()).containsExactly(seat1);

        var inactive = new Auditorium(java.util.UUID.randomUUID(), "Deleted Room",
                com.example.cinema.modules.theater.business.AuditoriumStatus.INACTIVE, NOW, NOW, NOW);
        when(auditoriumRepository.findById(inactive.id())).thenReturn(Optional.of(inactive));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.findActiveDetail(inactive.id()))
                .isInstanceOf(com.example.cinema.modules.theater.business.AuditoriumNotFoundException.class);
    }
}
