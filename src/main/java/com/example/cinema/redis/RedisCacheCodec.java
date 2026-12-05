package com.example.cinema.redis;

import com.example.cinema.cache.CacheNames;
import com.example.cinema.modules.movie.business.Movie;
import com.example.cinema.modules.movie.business.MovieModuleApi;
import com.example.cinema.modules.movie.business.MoviePage;
import com.example.cinema.modules.theater.business.AuditoriumPage;
import com.example.cinema.modules.theater.business.Showtime;
import com.example.cinema.modules.theater.business.ShowtimeModuleApi;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Explicit typed JSON codec for Redis L2 cache entries.
 * Spring Cache automatically unwraps Optional return values (empty -> null, present -> T),
 * so every cache maps directly to its unwrapped concrete type without polymorphic default typing.
 */
public class RedisCacheCodec {

    private static final String NULL_SENTINEL = "__CINEMA_NULL__";

    private static final Map<String, TypeReference<?>> VALUE_TYPES = Map.of(
            CacheNames.MOVIES_ACTIVE, new TypeReference<MoviePage>() {},
            CacheNames.MOVIE_DETAIL, new TypeReference<Movie>() {},
            CacheNames.MOVIE_SCHEDULING, new TypeReference<MovieModuleApi.MovieSnapshot>() {},
            CacheNames.AUDITORIUM_ACTIVE_PAGE, new TypeReference<AuditoriumPage>() {},
            CacheNames.AUDITORIUM_SEAT_LAYOUT, new TypeReference<List<ShowtimeModuleApi.SeatSnapshot>>() {},
            CacheNames.SHOWTIME_AUDITORIUM, new TypeReference<UUID>() {},
            CacheNames.SHOWTIMES_BY_MOVIE_DATE, new TypeReference<List<Showtime>>() {},
            CacheNames.SHOWTIME_DETAIL, new TypeReference<Showtime>() {}
    );

    private final ObjectMapper objectMapper;

    public RedisCacheCodec(ObjectMapper baseMapper) {
        this.objectMapper = baseMapper.copy()
                .findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    public String serialize(String cacheName, Object value) {
        if (value == null) {
            return NULL_SENTINEL;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize L2 cache entry for " + cacheName, ex);
        }
    }

    public Object deserialize(String cacheName, String payload) {
        if (payload == null || NULL_SENTINEL.equals(payload)) {
            return null;
        }
        TypeReference<?> typeRef = VALUE_TYPES.get(cacheName);
        if (typeRef == null) {
            throw new IllegalArgumentException("Unsupported L2 cache name: " + cacheName);
        }
        try {
            return objectMapper.readValue(payload, typeRef);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize L2 cache entry for " + cacheName, ex);
        }
    }
}
