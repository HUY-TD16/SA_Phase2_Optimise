package com.example.cinema.redis.stream;

import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.redis.RedisCircuitBreaker;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
@ConditionalOnProperty(name = {"cinema.cache.l2.enabled", "cinema.streams.enabled"}, havingValue = "true")
@EnableConfigurationProperties(RedisStreamProperties.class)
public class RedisStreamConfig {

    @Bean
    public BookingBackgroundTaskProcessor bookingBackgroundTaskProcessor(
            ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        return new BookingBackgroundTaskProcessor(meterRegistryProvider.getIfAvailable());
    }

    @Bean
    public BookingStreamProducer bookingStreamProducer(
            StringRedisTemplate stringRedisTemplate,
            RedisStreamProperties properties,
            RedisCircuitBreaker circuitBreaker,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        return new BookingStreamProducer(
                stringRedisTemplate,
                properties,
                circuitBreaker,
                objectMapper,
                meterRegistryProvider.getIfAvailable()
        );
    }

    @Bean
    public BookingStreamEventListener bookingStreamEventListener(BookingStreamProducer producer) {
        return new BookingStreamEventListener(producer);
    }

    @Bean
    public BookingStreamConsumer bookingStreamConsumer(
            StringRedisTemplate stringRedisTemplate,
            RedisStreamProperties properties,
            RedisCircuitBreaker circuitBreaker,
            BookingStreamProducer producer,
            BookingBackgroundTaskProcessor backgroundProcessor,
            ObjectProvider<BookingService> bookingServiceProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        return new BookingStreamConsumer(
                stringRedisTemplate,
                properties,
                circuitBreaker,
                producer,
                backgroundProcessor,
                bookingServiceProvider,
                meterRegistryProvider.getIfAvailable()
        );
    }
}
