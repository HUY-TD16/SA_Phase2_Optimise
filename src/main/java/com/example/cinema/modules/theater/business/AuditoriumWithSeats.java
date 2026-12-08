package com.example.cinema.modules.theater.business;

import java.util.List;

public record AuditoriumWithSeats(Auditorium auditorium, int seatCount, List<Seat> seats) {

    public AuditoriumWithSeats {
        seats = seats == null ? List.of() : List.copyOf(seats);
        if (seatCount < seats.size()) {
            seatCount = seats.size();
        }
    }

    public AuditoriumWithSeats(Auditorium auditorium, List<Seat> seats) {
        this(auditorium, seats == null ? 0 : seats.size(), seats);
    }
}
