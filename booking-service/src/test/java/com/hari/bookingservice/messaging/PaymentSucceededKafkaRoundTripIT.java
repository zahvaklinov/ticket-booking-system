package com.hari.bookingservice.messaging;

import com.hari.bookingservice.TestcontainersConfiguration;
import com.hari.bookingservice.booking.Booking;
import com.hari.bookingservice.booking.BookingConfirmationService;
import com.hari.bookingservice.booking.BookingRepository;
import com.hari.bookingservice.booking.BookingStatus;
import com.hari.bookingservice.event.EventBookability;
import com.hari.bookingservice.event.EventBookabilityRepository;
import com.hari.bookingservice.outbox.OutboxRepository;
import com.hari.bookingservice.seat.Seat;
import com.hari.bookingservice.seat.SeatRepository;
import com.hari.bookingservice.seat.SeatStatus;
import com.hari.bookingservice.seathold.SeatHoldRepository;
import com.hari.bookingservice.seathold.SeatHoldService;
import com.hari.bookingservice.seathold.SeatHoldStatus;
import com.hari.bookingservice.seathold.dto.CreateSeatHoldRequest;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end over a real broker: a PaymentSucceeded envelope, shaped as payment-service writes
 * it, is published to payment.lifecycle.v1 and the booking-service listener must turn it into a
 * confirmed booking.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentSucceededKafkaRoundTripIT {

    private static final String TOPIC = "payment.lifecycle.v1";

    // Started once for the class (and shared with the cached context); Testcontainers' Ryuk
    // removes it when the JVM exits. Pinned to 3.8.1, not compose's 3.9.0: with Testcontainers
    // 1.21.4, apache/kafka:3.9.0 exits at startup ("advertised.listeners cannot use the
    // nonroutable meta-address 0.0.0.0").
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.1");

    static {
        KAFKA.start();
        // Create the topic before the listener subscribes, so the test does not depend on
        // broker auto-creation timing.
        try (AdminClient admin = AdminClient.create(
                Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Could not create topic " + TOPIC, e);
        }
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired private SeatRepository seatRepository;
    @Autowired private SeatHoldRepository seatHoldRepository;
    @Autowired private EventBookabilityRepository eventBookabilityRepository;
    @Autowired private SeatHoldService seatHoldService;
    @Autowired private BookingConfirmationService confirmationService;
    @Autowired private BookingRepository bookingRepository;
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

    @Test
    void paymentSucceededOnKafkaProducesTheBooking() throws Exception {
        Seat a1 = seatRepository.saveAndFlush(new Seat(eventId, "A1", new BigDecimal("50.00"), "EUR"));
        Seat a2 = seatRepository.saveAndFlush(new Seat(eventId, "A2", new BigDecimal("50.00"), "EUR"));
        UUID holdId = seatHoldService.create(
                new CreateSeatHoldRequest(eventId, List.of(a1.getId(), a2.getId())),
                userId, UUID.randomUUID().toString()).id();
        confirmationService.reserveForPayment(holdId, Instant.now().plusSeconds(300));
        UUID paymentId = UUID.randomUUID();

        kafkaTemplate.send(TOPIC, paymentId.toString(), paymentSucceededJson(paymentId, holdId))
                .get(10, TimeUnit.SECONDS);

        Booking booking = awaitBooking(holdId, Duration.ofSeconds(30))
                .orElseThrow(() -> new AssertionError("no booking within 30 s for hold " + holdId));

        assertEquals(BookingStatus.CONFIRMED, booking.getStatus());
        assertEquals(1, bookingRepository.count());
        assertEquals(SeatHoldStatus.CONFIRMED,
                seatHoldRepository.findById(holdId).orElseThrow().getStatus());
        assertEquals(SeatStatus.BOOKED, seatRepository.findById(a1.getId()).orElseThrow().getStatus());
        assertEquals(SeatStatus.BOOKED, seatRepository.findById(a2.getId()).orElseThrow().getStatus());
        assertEquals(1, outboxRepository.findAll().stream()
                .filter(entry -> entry.getEventType().equals("BookingConfirmed"))
                .count());
    }

    /** Envelope in the wire shape of payment-service's OutboxWriter. */
    private String paymentSucceededJson(UUID paymentId, UUID holdId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("paymentId", paymentId.toString());
        payload.put("holdId", holdId.toString());
        payload.put("userId", userId.toString());
        payload.put("amount", new BigDecimal("100.00"));
        payload.put("currency", "EUR");

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", UUID.randomUUID().toString());
        envelope.put("eventType", "PaymentSucceeded");
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("producer", "payment-service");
        envelope.put("correlationId", UUID.randomUUID().toString());
        envelope.put("causationId", null);
        envelope.put("aggregateId", paymentId.toString());
        envelope.put("payloadSchemaVersion", 1);
        envelope.put("payload", payload);
        return jsonMapper.writeValueAsString(envelope);
    }

    private Optional<Booking> awaitBooking(UUID holdId, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            Optional<Booking> booking = bookingRepository.findBySourceHoldId(holdId);
            if (booking.isPresent()) {
                return booking;
            }
            Thread.sleep(250);
        }
        return Optional.empty();
    }
}
