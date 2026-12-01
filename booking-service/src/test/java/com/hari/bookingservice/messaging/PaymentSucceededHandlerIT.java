package com.hari.bookingservice.messaging;

import com.hari.bookingservice.TestcontainersConfiguration;
import com.hari.bookingservice.booking.Booking;
import com.hari.bookingservice.booking.BookingConfirmationService;
import com.hari.bookingservice.booking.BookingItem;
import com.hari.bookingservice.booking.BookingItemRepository;
import com.hari.bookingservice.booking.BookingRepository;
import com.hari.bookingservice.booking.BookingStatus;
import com.hari.bookingservice.event.EventBookability;
import com.hari.bookingservice.event.EventBookabilityRepository;
import com.hari.bookingservice.messaging.events.PaymentSucceededPayload;
import com.hari.bookingservice.outbox.OutboxRepository;
import com.hari.bookingservice.seat.Seat;
import com.hari.bookingservice.seat.SeatRepository;
import com.hari.bookingservice.seat.SeatStatus;
import com.hari.bookingservice.seathold.SeatHold;
import com.hari.bookingservice.seathold.SeatHoldItem;
import com.hari.bookingservice.seathold.SeatHoldItemRepository;
import com.hari.bookingservice.seathold.SeatHoldRepository;
import com.hari.bookingservice.seathold.SeatHoldService;
import com.hari.bookingservice.seathold.SeatHoldStatus;
import com.hari.bookingservice.seathold.dto.CreateSeatHoldRequest;
import com.hari.bookingservice.seathold.dto.SeatHoldResponse;
import com.hari.bookingservice.seathold.exceptions.SeatHoldNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Drives the PaymentSucceeded path through PaymentLifecycleHandler.handle — the same entry point
 * the Kafka listener uses — so consumer dedup and confirmation are exercised together.
 * No Kafka broker here; PaymentSucceededKafkaRoundTripIT covers the wire.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentSucceededHandlerIT {

    @Autowired private PaymentLifecycleHandler handler;
    @Autowired private ProcessedMessageRepository processedMessageRepository;
    @Autowired private SeatRepository seatRepository;
    @Autowired private SeatHoldRepository seatHoldRepository;
    @Autowired private SeatHoldItemRepository seatHoldItemRepository;
    @Autowired private EventBookabilityRepository eventBookabilityRepository;
    @Autowired private SeatHoldService seatHoldService;
    @Autowired private BookingConfirmationService confirmationService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingItemRepository bookingItemRepository;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private JsonMapper jsonMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private UUID eventId;
    private UUID userId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE seat_hold_item, booking_item, booking, seat_hold, seat, "
                + "event_bookability, idempotency_key, outbox, processed_message CASCADE");

        eventId = UUID.randomUUID();
        userId = UUID.randomUUID();
        Instant now = Instant.now();
        eventBookabilityRepository.save(new EventBookability(
                eventId, "PUBLISHED",
                now.minus(1, ChronoUnit.DAYS),
                now.plus(30, ChronoUnit.DAYS),
                now.plus(31, ChronoUnit.DAYS)));
    }

    // ---------- AC1 ----------

    @Test
    void paidHoldBecomesABooking() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));

        handler.handle(paymentSucceeded(UUID.randomUUID(), holdId, userId, "100.00", "EUR"));

        List<Booking> bookings = bookingRepository.findAll();
        assertEquals(1, bookings.size());
        Booking booking = bookings.get(0);
        assertEquals(BookingStatus.CONFIRMED, booking.getStatus());
        assertEquals(holdId, booking.getSourceHoldId());
        assertEquals(userId, booking.getUserId());
        assertEquals(0, new BigDecimal("100.00").compareTo(booking.getTotalAmount()));

        List<SeatHoldItem> holdItems = seatHoldItemRepository.findBySeatHoldId(holdId).stream()
                .sorted(Comparator.comparing(SeatHoldItem::getSeatId)).toList();
        List<BookingItem> items = bookingItemRepository.findByBookingId(booking.getId()).stream()
                .sorted(Comparator.comparing(BookingItem::getSeatId)).toList();
        assertEquals(holdItems.size(), items.size());
        for (int i = 0; i < items.size(); i++) {
            assertEquals(holdItems.get(i).getSeatId(), items.get(i).getSeatId());
            assertEquals(0, holdItems.get(i).getPrice().compareTo(items.get(i).getPrice()));
            assertEquals(holdItems.get(i).getCurrency(), items.get(i).getCurrency());
        }

        assertSeats(SeatStatus.BOOKED, a1, a2);
        assertEquals(SeatHoldStatus.CONFIRMED, holdStatus(holdId));
        assertEquals(1, countOutboxEvents("BookingConfirmed"));
        assertEquals(0, countOutboxEvents("BookingConfirmationFailed"));
    }

    // ---------- AC2 ----------

    @Test
    void redeliveryWithSameEventIdCreatesNothingTwice() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));
        EventEnvelope envelope = paymentSucceeded(UUID.randomUUID(), holdId, userId, "100.00", "EUR");

        handler.handle(envelope);
        handler.handle(envelope);

        assertEquals(1, bookingRepository.count());
        assertEquals(1, countOutboxEvents("BookingConfirmed"));
        assertEquals(0, countOutboxEvents("BookingConfirmationFailed"));
        assertTrue(processedMessageRepository.existsById(envelope.eventId()));
    }

    @Test
    void redeliveryWithNewEventIdCreatesNothingTwice() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, userId, "100.00", "EUR"));
        handler.handle(paymentSucceeded(paymentId, holdId, userId, "100.00", "EUR"));

        assertEquals(1, bookingRepository.count());
        assertEquals(1, countOutboxEvents("BookingConfirmed"));
        assertEquals(0, countOutboxEvents("BookingConfirmationFailed"));
        assertEquals(2, processedMessageRepository.count());
    }

    // ---------- AC3 ----------

    @Test
    void amountMismatchIsRefundedNotBooked() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, userId, "90.00", "EUR"));

        assertRefundedAndUntouched(paymentId, holdId, a1, a2);
    }

    @Test
    void currencyMismatchIsRefundedNotBooked() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, userId, "100.00", "USD"));

        assertRefundedAndUntouched(paymentId, holdId, a1, a2);
    }

    // ---------- AC4 ----------

    @Test
    void expiredHoldIsRefundedNotBooked() {
        Seat a1 = createSeat("A1", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1));
        SeatHold hold = seatHoldRepository.findById(holdId).orElseThrow();
        hold.expire(Instant.now());
        seatHoldRepository.saveAndFlush(hold);
        SeatStatus seatBefore = seatStatus(a1);
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, userId, "50.00", "EUR"));

        assertEquals(0, bookingRepository.count());
        assertEquals(SeatHoldStatus.EXPIRED, holdStatus(holdId));
        assertEquals(seatBefore, seatStatus(a1), "seats are not changed");
        assertEquals(0, countOutboxEvents("BookingConfirmed"));
        assertEquals(List.of(paymentId.toString()), failurePaymentIds());
    }

    @Test
    void releasedHoldIsRefundedNotBooked() {
        Seat a1 = createSeat("A1", "50.00");
        SeatHoldResponse hold = createHold(List.of(a1));
        seatHoldService.release(hold.id(), userId);
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, hold.id(), userId, "50.00", "EUR"));

        assertEquals(0, bookingRepository.count());
        assertEquals(SeatHoldStatus.RELEASED, holdStatus(hold.id()));
        assertSeats(SeatStatus.AVAILABLE, a1);
        assertEquals(0, countOutboxEvents("BookingConfirmed"));
        assertEquals(List.of(paymentId.toString()), failurePaymentIds());
    }

    @Test
    void paymentAfterTheDeadlineIsRefundedNotBooked() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createHold(List.of(a1, a2)).id();
        // Deadline already passed, but the sweeper has not run: the hold is still PAYMENT_PENDING.
        confirmationService.reserveForPayment(holdId, Instant.now().minusSeconds(30));
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, userId, "100.00", "EUR"));

        assertRefundedAndUntouched(paymentId, holdId, a1, a2);
    }

    // ---------- AC5 ----------

    @Test
    void paymentFromAnotherCustomerIsRefundedNotBooked() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, UUID.randomUUID(), "100.00", "EUR"));

        assertRefundedAndUntouched(paymentId, holdId, a1, a2);
    }

    // ---------- AC6 ----------

    @Test
    void holdWithASlippedSeatIsReleasedAndRefunded() {
        Seat a1 = createSeat("A1", "50.00");
        Seat a2 = createSeat("A2", "50.00");
        UUID holdId = createPaymentPendingHold(List.of(a1, a2));
        jdbcTemplate.update("UPDATE seat SET status = 'AVAILABLE', active_hold_id = NULL, "
                + "hold_expires_at = NULL WHERE id = ?", a2.getId());
        UUID paymentId = UUID.randomUUID();

        handler.handle(paymentSucceeded(paymentId, holdId, userId, "100.00", "EUR"));

        assertEquals(0, bookingRepository.count());
        assertEquals(SeatHoldStatus.RELEASED, holdStatus(holdId));
        assertSeats(SeatStatus.AVAILABLE, a1, a2);
        assertNull(seatRepository.findById(a1.getId()).orElseThrow().getActiveHoldId());
        assertEquals(0, countOutboxEvents("BookingConfirmed"));
        assertEquals(List.of(paymentId.toString()), failurePaymentIds());
    }

    // ---------- unknown hold ----------

    @Test
    void unknownHoldThrowsAndIsNotMarkedProcessed() {
        EventEnvelope envelope =
                paymentSucceeded(UUID.randomUUID(), UUID.randomUUID(), userId, "50.00", "EUR");

        assertThrows(SeatHoldNotFoundException.class, () -> handler.handle(envelope));

        assertFalse(processedMessageRepository.existsById(envelope.eventId()),
                "the message must be retried and dead-lettered, not swallowed");
        assertEquals(0, bookingRepository.count());
        assertEquals(0, outboxRepository.count());
    }

    // ---------- fixtures ----------

    private EventEnvelope paymentSucceeded(UUID paymentId, UUID holdId, UUID payerId,
                                           String amount, String currency) {
        return new EventEnvelope(
                UUID.randomUUID(), "PaymentSucceeded", 1, Instant.now(), "payment-service",
                UUID.randomUUID().toString(), null, paymentId.toString(), 1,
                jsonMapper.valueToTree(new PaymentSucceededPayload(
                        paymentId, holdId, payerId, new BigDecimal(amount), currency)));
    }

    private void assertRefundedAndUntouched(UUID paymentId, UUID holdId, Seat... seats) {
        assertEquals(0, bookingRepository.count());
        assertEquals(SeatHoldStatus.PAYMENT_PENDING, holdStatus(holdId));
        for (Seat seat : seats) {
            Seat reloaded = seatRepository.findById(seat.getId()).orElseThrow();
            assertEquals(SeatStatus.HELD, reloaded.getStatus());
            assertEquals(holdId, reloaded.getActiveHoldId());
        }
        assertEquals(0, countOutboxEvents("BookingConfirmed"));
        assertEquals(List.of(paymentId.toString()), failurePaymentIds());
    }

    private void assertSeats(SeatStatus expected, Seat... seats) {
        for (Seat seat : seats) {
            assertEquals(expected, seatStatus(seat), "seat " + seat.getSeatLabel());
        }
    }

    private SeatStatus seatStatus(Seat seat) {
        return seatRepository.findById(seat.getId()).orElseThrow().getStatus();
    }

    private SeatHoldStatus holdStatus(UUID holdId) {
        return seatHoldRepository.findById(holdId).orElseThrow().getStatus();
    }

    private Seat createSeat(String label, String price) {
        return seatRepository.saveAndFlush(new Seat(eventId, label, new BigDecimal(price), "EUR"));
    }

    private SeatHoldResponse createHold(List<Seat> seats) {
        return seatHoldService.create(
                new CreateSeatHoldRequest(eventId, seats.stream().map(Seat::getId).toList()),
                userId,
                UUID.randomUUID().toString());
    }

    private UUID createPaymentPendingHold(List<Seat> seats) {
        UUID holdId = createHold(seats).id();
        confirmationService.reserveForPayment(holdId, Instant.now().plusSeconds(300));
        return holdId;
    }

    private List<String> failurePaymentIds() {
        return outboxRepository.findAll().stream()
                .filter(entry -> entry.getEventType().equals("BookingConfirmationFailed"))
                .map(entry -> jsonMapper.readTree(entry.getPayload())
                        .get("payload").get("paymentId").asString())
                .toList();
    }

    private long countOutboxEvents(String eventType) {
        return outboxRepository.findAll().stream()
                .filter(entry -> entry.getEventType().equals(eventType))
                .count();
    }
}
