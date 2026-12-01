package com.hari.bookingservice.messaging;

import com.hari.bookingservice.booking.BookingConfirmationService;
import com.hari.bookingservice.booking.ConfirmationResult;
import com.hari.bookingservice.messaging.events.PaymentCancelledPayload;
import com.hari.bookingservice.messaging.events.PaymentSucceededPayload;
import com.hari.bookingservice.seathold.SeatHoldService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentLifecycleHandler {

    private static final Logger log = LoggerFactory.getLogger(PaymentLifecycleHandler.class);

    private final SeatHoldService seatHoldService;
    private final BookingConfirmationService bookingConfirmationService;
    private final ProcessedMessageRepository processedMessageRepository;
    private final JsonMapper jsonMapper;

    public PaymentLifecycleHandler(SeatHoldService seatHoldService,
                                   BookingConfirmationService bookingConfirmationService,
                                   ProcessedMessageRepository processedMessageRepository,
                                   JsonMapper jsonMapper) {
        this.seatHoldService = seatHoldService;
        this.bookingConfirmationService = bookingConfirmationService;
        this.processedMessageRepository = processedMessageRepository;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Dedup and effect share this transaction: if the effect throws (e.g. an unknown hold),
     * no ProcessedMessage row is written and the message is retried, then dead-lettered.
     */
    @Transactional
    public void handle(EventEnvelope envelope) {
        if (processedMessageRepository.existsById(envelope.eventId())) {
            log.debug("Skipping already-processed message {} ({})",
                    envelope.eventId(), envelope.eventType());
            return;
        }

        switch (envelope.eventType()) {
            case "PaymentCancelled" -> releaseHold(envelope);
            case "PaymentSucceeded" -> confirmBooking(envelope);
            default -> log.debug("Ignoring unhandled event type {}", envelope.eventType());
        }

        processedMessageRepository.save(
                new ProcessedMessage(envelope.eventId(), envelope.eventType()));
    }

    private void releaseHold(EventEnvelope envelope) {
        PaymentCancelledPayload payload =
                jsonMapper.treeToValue(envelope.payload(), PaymentCancelledPayload.class);

        seatHoldService.releaseAfterPaymentCancelled(payload.holdId());

        log.info("Released hold {} after cancellation of payment {}",
                payload.holdId(), payload.paymentId());
    }

    private void confirmBooking(EventEnvelope envelope) {
        PaymentSucceededPayload payload =
                jsonMapper.treeToValue(envelope.payload(), PaymentSucceededPayload.class);

        ConfirmationResult result = bookingConfirmationService.confirmFromPayment(
                payload.paymentId(), payload.holdId(), payload.userId(),
                payload.amount(), payload.currency());

        if (result.isConfirmed()) {
            log.info("Booking {} confirmed for hold {} after payment {}",
                    result.booking().getId(), payload.holdId(), payload.paymentId());
        } else {
            log.warn("Payment {} for hold {} did not confirm a booking: {}",
                    payload.paymentId(), payload.holdId(), result.failureReason());
        }
    }
}
