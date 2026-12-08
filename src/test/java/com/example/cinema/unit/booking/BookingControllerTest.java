package com.example.cinema.unit.booking;

import com.example.cinema.modules.booking.api.AdminBookingController;
import com.example.cinema.modules.booking.api.BookingController;
import com.example.cinema.modules.booking.api.BookingDetailResponse;
import com.example.cinema.modules.booking.api.BookingPageResponse;
import com.example.cinema.modules.booking.api.BookingResponseEnvelope;
import com.example.cinema.modules.booking.api.CreateBookingRequest;
import com.example.cinema.modules.booking.business.Booking;
import com.example.cinema.modules.booking.business.BookingPage;
import com.example.cinema.modules.booking.business.BookingService;
import com.example.cinema.modules.booking.business.BookingStatus;
import com.example.cinema.modules.booking.business.BookingSummary;
import com.example.cinema.modules.booking.business.PaymentStatus;
import com.example.cinema.modules.booking.business.bookingSeat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BookingControllerTest {

    private BookingService bookingService;
    private BookingController bookingController;
    private AdminBookingController adminBookingController;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        bookingService = mock(BookingService.class);
        bookingController = new BookingController(bookingService);
        adminBookingController = new AdminBookingController(bookingService);
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Test
    void createReturns201WrappedInDataEnvelopeWithIdAliasAndBookingCode() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        UUID seatId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-06T08:00:00Z");

        Booking created = new Booking(
                bookingId,
                "BK-112233445566",
                userId,
                showtimeId,
                List.of(new bookingSeat(seatId, new BigDecimal("100000.00"))),
                new BigDecimal("100000.00"),
                createdAt,
                PaymentStatus.PENDING,
                BookingStatus.CONFIRMED,
                null
        );
        when(bookingService.createBooking(userId, showtimeId, List.of(seatId), null)).thenReturn(created);

        CreateBookingRequest request = new CreateBookingRequest();
        request.setShowtimeId(showtimeId);
        request.setSeatIds(List.of(seatId));

        ResponseEntity<BookingResponseEnvelope<BookingDetailResponse>> response =
                bookingController.create(request, userId, null);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response.getBody()));
        JsonNode data = json.get("data");
        assertEquals(bookingId.toString(), data.get("id").asText());
        assertEquals(bookingId.toString(), data.get("bookingId").asText());
        assertEquals("BK-112233445566", data.get("bookingCode").asText());
        assertEquals("CONFIRMED", data.get("status").asText());
        assertEquals(showtimeId.toString(), data.get("showtimeId").asText());
        assertEquals(1, data.get("seats").size());
        assertTrue(data.get("cancelledAt").isNull());
    }

    @Test
    void createForwardsOptionalIdempotencyKeyHeaderToBookingService() throws Exception {
        var createMethod = BookingController.class.getMethod(
                "create", CreateBookingRequest.class, UUID.class, String.class);
        RequestHeader headerAnnotation = createMethod.getParameters()[2].getAnnotation(RequestHeader.class);
        assertEquals("Idempotency-Key", headerAnnotation.value());
        assertFalse(headerAnnotation.required());

        UUID userId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        UUID seatId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Booking created = new Booking(
                bookingId,
                userId,
                showtimeId,
                List.of(new bookingSeat(seatId, new BigDecimal("100000.00"))),
                new BigDecimal("100000.00")
        );
        when(bookingService.createBooking(userId, showtimeId, List.of(seatId), "idem-header-1"))
                .thenReturn(created);

        CreateBookingRequest request = new CreateBookingRequest();
        request.setShowtimeId(showtimeId);
        request.setSeatIds(List.of(seatId));

        ResponseEntity<BookingResponseEnvelope<BookingDetailResponse>> response =
                bookingController.create(request, userId, "idem-header-1");

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals(bookingId, response.getBody().data().getBookingId());
        verify(bookingService).createBooking(userId, showtimeId, List.of(seatId), "idem-header-1");
    }

    @Test
    void listMyBookingsSupportsBothRootAndMeRoutesAndReturnsPaginationAndMetaEnvelope() throws Exception {
        GetMapping mapping = BookingController.class
                .getMethod("getAllByUserId", UUID.class, int.class, Integer.class, Integer.class)
                .getAnnotation(GetMapping.class);
        assertEquals(Set.of("", "/me"), Set.of(mapping.value()));

        UUID userId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        BookingSummary summary = new BookingSummary(
                bookingId,
                "BK-AABBCCDDEEFF",
                userId,
                showtimeId,
                BookingStatus.CONFIRMED,
                new BigDecimal("120000.00"),
                PaymentStatus.PAID,
                Instant.parse("2026-12-06T08:00:00Z"),
                null
        );
        when(bookingService.getBookingSummariesByUserId(userId, 2, 10))
                .thenReturn(new BookingPage(List.of(summary), 2, 10, 11, 2));

        ResponseEntity<BookingPageResponse> response = bookingController.getAllByUserId(userId, 2, null, 10);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response.getBody()));
        assertEquals(1, json.get("data").size());
        JsonNode item = json.get("data").get(0);
        assertEquals(bookingId.toString(), item.get("id").asText());
        assertEquals(bookingId.toString(), item.get("bookingId").asText());
        assertEquals("BK-AABBCCDDEEFF", item.get("bookingCode").asText());
        assertEquals("CONFIRMED", item.get("status").asText());
        assertFalse(item.has("seats"));

        assertEquals(2, json.get("pagination").get("page").asInt());
        assertEquals(10, json.get("pagination").get("size").asInt());
        assertEquals(11, json.get("pagination").get("totalElements").asLong());
        assertEquals(2, json.get("pagination").get("totalPages").asInt());

        assertEquals(2, json.get("meta").get("page").asInt());
        assertEquals(10, json.get("meta").get("pageSize").asInt());
        assertEquals(11, json.get("meta").get("totalItems").asLong());
        assertEquals(2, json.get("meta").get("totalPages").asInt());
    }

    @Test
    void detailEndpointWrapsDataAndPropagatesAdminRole() {
        UUID adminId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        Booking booking = new Booking(
                bookingId,
                ownerId,
                UUID.randomUUID(),
                List.of(new bookingSeat(UUID.randomUUID(), new BigDecimal("90000.00"))),
                new BigDecimal("90000.00")
        );
        when(bookingService.getBooking(adminId, bookingId, true)).thenReturn(booking);

        var adminAuth = UsernamePasswordAuthenticationToken.authenticated(
                adminId, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        ResponseEntity<BookingResponseEnvelope<BookingDetailResponse>> response =
                bookingController.getByUserIdAndBookingId(bookingId, adminId, adminAuth);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(bookingId, response.getBody().data().getId());
        assertEquals(bookingId, response.getBody().data().getBookingId());
        verify(bookingService).getBooking(adminId, bookingId, true);
    }

    @Test
    void adminListEndpointReturnsEnvelopeWithFiltersAndResolvedPageSize() {
        UUID userId = UUID.randomUUID();
        UUID showtimeId = UUID.randomUUID();
        when(bookingService.getAdminBookingSummaries(BookingStatus.CANCELLED, userId, showtimeId, 1, 25))
                .thenReturn(new BookingPage(List.of(), 1, 25, 0, 0));

        ResponseEntity<BookingPageResponse> response = adminBookingController.listAll(
                BookingStatus.CANCELLED, userId, showtimeId, 1, 25, 10);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().data().size());
        assertEquals(25, response.getBody().pagination().size());
        assertEquals(25, response.getBody().meta().pageSize());
        verify(bookingService).getAdminBookingSummaries(BookingStatus.CANCELLED, userId, showtimeId, 1, 25);
    }
}
