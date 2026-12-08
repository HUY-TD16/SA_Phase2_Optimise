package com.example.cinema.modules.booking.api;

public record BookingResponseEnvelope<T>(T data) {
    public static <T> BookingResponseEnvelope<T> of(T data) {
        return new BookingResponseEnvelope<>(data);
    }
}
