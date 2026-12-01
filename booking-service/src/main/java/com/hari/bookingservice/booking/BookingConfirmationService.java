package com.hari.bookingservice.booking;

import com.hari.bookingservice.outbox.BookingConfirmationFailedPayload;
import com.hari.bookingservice.outbox.OutboxWriter;
import com.hari.bookingservice.outbox.events.BookingConfirmedPayload;
import com.hari.bookingservice.seat.SeatRepository;
import com.hari.bookingservice.seat.SeatStatus;
import com.hari.bookingservice.seathold.*;
import com.hari.bookingservice.seathold.exceptions.SeatHoldNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class BookingConfirmationService {

    private final SeatHoldRepository seatHoldRepository;
    private final SeatHoldItemRepository seatHoldItemRepository;
    private final SeatRepository seatRepository;
    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final OutboxWriter outboxWriter;
    private final Clock clock;
    private static final Logger log = LoggerFactory.getLogger(BookingConfirmationService.class);

    public BookingConfirmationService(SeatHoldRepository seatHoldRepository,
                                      SeatHoldItemRepository seatHoldItemRepository,
                                      SeatRepository seatRepository,
                                      BookingRepository bookingRepository,
                                      BookingItemRepository bookingItemRepository,
                                      OutboxWriter outboxWriter,
                                      Clock clock) {
        this.seatHoldRepository = seatHoldRepository;
        this.seatHoldItemRepository = seatHoldItemRepository;
        this.seatRepository = seatRepository;
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.outboxWriter = outboxWriter;
        this.clock = clock;
    }

    /**
     * Confirms a booking from a successful payment. Called by the PaymentSucceeded consumer
     * ({@code PaymentLifecycleHandler}) inside the consumer's dedup transaction.
     *
     * Checks run in the order of requirements §18 step 5: existing booking (redelivery) -> hold
     * exists -> the hold accepts the payment ({@link SeatHold#checkPayment}: PAYMENT_PENDING ->
     * payment deadline not passed -> amount/currency match -> the payer owns the hold) -> every
     * seat is still held by this hold. The payment rules live in the entity, which re-checks
     * them in {@link SeatHold#confirm} so no other caller can confirm a hold without a matching
     * payment; this service owns only the BookingConfirmationFailed reason texts.
     *
     * Failure paths publish BookingConfirmationFailed rather than throwing. This is not a style
     * choice: throwing would roll back the transaction and take the outbox row with it, so no
     * refund would ever be triggered — leaving a customer charged for a booking that does not
     * exist. Two cases still throw: a hold that does not exist at all (the message references
     * something impossible and should be retried and dead-lettered), and a seat that slips away
     * between the seat check and the booking update (rolled back and retried; the retry then
     * takes the release-and-refund path).
     */
    @Transactional
    public ConfirmationResult confirmFromPayment(UUID paymentId, UUID holdId, UUID paidByUserId,
                                                 BigDecimal paidAmount, String paidCurrency) {

        // UNIQUE(source_hold_id) is the database-level backstop behind this check.
        Booking existing = bookingRepository.findBySourceHoldId(holdId).orElse(null);
        if (existing != null) {
            return ConfirmationResult.confirmed(existing);
        }

        SeatHold hold = seatHoldRepository.findById(holdId)
                .orElseThrow(() -> new SeatHoldNotFoundException(holdId));

        Instant now = clock.instant();

        Optional<PaymentRejection> rejection =
                hold.checkPayment(paidByUserId, paidAmount, paidCurrency, now);
        if (rejection.isPresent()) {
            return failConfirmation(paymentId, hold,
                    reasonFor(rejection.get(), hold, paidByUserId, paidAmount, paidCurrency));
        }

        List<SeatHoldItem> holdItems = seatHoldItemRepository.findBySeatHoldId(holdId);

        // Verify every seat is still held by this hold before mutating anything (§18 step 5).
        // If one slipped, there is no partial confirmation: release the hold and whatever seats
        // it still holds, and publish the failure so the payment is refunded (§14).
        List<UUID> seatIds = holdItems.stream().map(SeatHoldItem::getSeatId).toList();
        long stillHeld = seatRepository.findAllById(seatIds).stream()
                .filter(seat -> seat.getStatus() == SeatStatus.HELD
                        && holdId.equals(seat.getActiveHoldId()))
                .count();
        if (stillHeld != holdItems.size()) {
            // Entity change BEFORE the bulk update: releaseSeatsForHold flushes it first
            // (flushAutomatically) and then detaches it (clearAutomatically).
            hold.releaseAfterFailedConfirmation(now);
            seatRepository.releaseSeatsForHold(holdId);
            return failConfirmation(paymentId, hold,
                    "only " + stillHeld + " of " + holdItems.size()
                            + " seat(s) are still held by the hold");
        }

        // Must happen BEFORE bookSeatsForHold: that query's clearAutomatically = true detaches
        // this entity, after which dirty checking would silently ignore the change.
        // flushAutomatically = true on the query pushes this update out first.
        hold.confirm(paidByUserId, paidAmount, paidCurrency, now);

        int seatsBooked = seatRepository.bookSeatsForHold(holdId);
        if (seatsBooked != holdItems.size()) {
            // A seat slipped between the check above and this update. Throwing rolls back the
            // whole transaction (including the consumer's ProcessedMessage row), so the Kafka
            // retry re-runs this method and the seat check takes the release-and-refund path.
            throw new IllegalStateException("expected to book " + holdItems.size()
                    + " seat(s) for hold " + holdId + " but updated " + seatsBooked);
        }

        Booking booking = bookingRepository.saveAndFlush(new Booking(
                holdId,
                hold.getEventId(),
                hold.getUserId(),
                hold.getTotalAmount(),
                hold.getCurrency(),
                now));

        bookingItemRepository.saveAll(holdItems.stream()
                .map(item -> new BookingItem(booking.getId(), item.getSeatId(),
                        item.getPrice(), item.getCurrency()))
                .toList());

        outboxWriter.write("BookingConfirmed", booking.getId(), new BookingConfirmedPayload(
                booking.getId(),
                holdId,
                booking.getEventId(),
                booking.getUserId(),
                holdItems.stream().map(SeatHoldItem::getSeatId).toList(),
                booking.getTotalAmount(),
                booking.getCurrency(),
                booking.getConfirmedAt()));

        return ConfirmationResult.confirmed(booking);
    }

    /**
     * Called by Payment Service via POST /internal/seat-holds/{holdId}/reserve-for-payment.
     */
    @Transactional
    public void reserveForPayment(UUID holdId, Instant paymentDeadlineAt) {
        SeatHold hold = seatHoldRepository.findById(holdId)
                .orElseThrow(() -> new SeatHoldNotFoundException(holdId));
        hold.reserveForPayment(paymentDeadlineAt);
    }

    /**
     * The BookingConfirmationFailed reason text for each rejection. The wording is part of the
     * published payload, so it stays here rather than in the entity and must not change.
     */
    private static String reasonFor(PaymentRejection rejection, SeatHold hold, UUID paidByUserId,
                                    BigDecimal paidAmount, String paidCurrency) {
        return switch (rejection) {
            case NOT_PAYMENT_PENDING ->
                    "hold is " + hold.getStatus() + ", expected PAYMENT_PENDING";
            case PAYMENT_DEADLINE_PASSED ->
                    "payment deadline " + hold.getPaymentDeadlineAt() + " has passed";
            case AMOUNT_OR_CURRENCY_MISMATCH ->
                    "payment " + paidAmount + " " + paidCurrency
                            + " does not match hold total " + hold.getTotalAmount()
                            + " " + hold.getCurrency();
            case NOT_HOLD_OWNER ->
                    "payment was made by user " + paidByUserId
                            + " but the hold belongs to another user";
        };
    }

    private ConfirmationResult failConfirmation(UUID paymentId, SeatHold hold, String reason) {
        outboxWriter.write("BookingConfirmationFailed", hold.getId(),
                new BookingConfirmationFailedPayload(
                        paymentId, hold.getId(), hold.getEventId(), hold.getUserId(), reason));

        log.warn("Booking confirmation failed for hold {}: {}", hold.getId(), reason);
        return ConfirmationResult.failed(reason);
    }
}