package com.hari.bookingservice.seathold;

import com.hari.bookingservice.seathold.exceptions.PaymentNotAcceptedException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SeatHoldTest {

    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    private static final UUID OWNER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OTHER_USER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final BigDecimal TOTAL = new BigDecimal("100.00");
    private static final String EUR = "EUR";

    private static final Instant CREATED = Instant.parse("2026-06-01T10:00:00Z");
    private static final Instant EXPIRES_AT = CREATED.plusSeconds(600);
    private static final Instant DEADLINE = CREATED.plusSeconds(900);
    private static final Instant BEFORE_DEADLINE = DEADLINE.minusSeconds(60);
    private static final Instant AFTER_DEADLINE = DEADLINE.plusSeconds(1);

    private static SeatHold activeHold() {
        return new SeatHold(EVENT_ID, OWNER_ID, EXPIRES_AT, TOTAL, EUR);
    }

    private static SeatHold paymentPendingHold() {
        SeatHold hold = activeHold();
        hold.reserveForPayment(DEADLINE);
        return hold;
    }

    // --- acceptable payment ---

    @Test
    void acceptablePayment_isAcceptedAndConfirms() {
        SeatHold hold = paymentPendingHold();

        // Same amount at a different scale: compared with compareTo, not equals.
        BigDecimal sameAmountOtherScale = new BigDecimal("100.0");
        assertEquals(Optional.empty(),
                hold.checkPayment(OWNER_ID, sameAmountOtherScale, EUR, BEFORE_DEADLINE));

        hold.confirm(OWNER_ID, sameAmountOtherScale, EUR, BEFORE_DEADLINE);

        assertEquals(SeatHoldStatus.CONFIRMED, hold.getStatus());
        assertEquals(BEFORE_DEADLINE, hold.getConfirmedAt());
    }

    // --- wrong status ---

    @Test
    void wrongStatus_active_isRejectedAndConfirmThrows() {
        assertRejectedAndConfirmThrows(activeHold(), OWNER_ID, TOTAL, EUR, BEFORE_DEADLINE,
                PaymentRejection.NOT_PAYMENT_PENDING, SeatHoldStatus.ACTIVE);
    }

    @Test
    void wrongStatus_expired_isRejectedAndConfirmThrows() {
        SeatHold hold = paymentPendingHold();
        hold.expire(AFTER_DEADLINE);

        assertRejectedAndConfirmThrows(hold, OWNER_ID, TOTAL, EUR, BEFORE_DEADLINE,
                PaymentRejection.NOT_PAYMENT_PENDING, SeatHoldStatus.EXPIRED);
    }

    @Test
    void wrongStatus_released_isRejectedAndConfirmThrows() {
        SeatHold hold = activeHold();
        hold.release(BEFORE_DEADLINE);

        assertRejectedAndConfirmThrows(hold, OWNER_ID, TOTAL, EUR, BEFORE_DEADLINE,
                PaymentRejection.NOT_PAYMENT_PENDING, SeatHoldStatus.RELEASED);
    }

    // --- deadline ---

    @Test
    void deadlinePassed_isRejectedAndConfirmThrows() {
        assertRejectedAndConfirmThrows(paymentPendingHold(), OWNER_ID, TOTAL, EUR, AFTER_DEADLINE,
                PaymentRejection.PAYMENT_DEADLINE_PASSED, SeatHoldStatus.PAYMENT_PENDING);
    }

    @Test
    void deadlineExactlyNow_isAccepted() {
        SeatHold hold = paymentPendingHold();

        assertEquals(Optional.empty(), hold.checkPayment(OWNER_ID, TOTAL, EUR, DEADLINE));

        hold.confirm(OWNER_ID, TOTAL, EUR, DEADLINE);
        assertEquals(SeatHoldStatus.CONFIRMED, hold.getStatus());
        assertEquals(DEADLINE, hold.getConfirmedAt());
    }

    @Test
    void noDeadline_isNotCheckedAndPaymentIsAccepted() {
        SeatHold hold = activeHold();
        hold.reserveForPayment(null);
        Instant muchLater = DEADLINE.plusSeconds(86_400);

        assertEquals(Optional.empty(), hold.checkPayment(OWNER_ID, TOTAL, EUR, muchLater));

        hold.confirm(OWNER_ID, TOTAL, EUR, muchLater);
        assertEquals(SeatHoldStatus.CONFIRMED, hold.getStatus());
        assertEquals(muchLater, hold.getConfirmedAt());
    }

    // --- amount / currency ---

    @Test
    void amountMismatch_isRejectedAndConfirmThrows() {
        assertRejectedAndConfirmThrows(paymentPendingHold(), OWNER_ID, new BigDecimal("90.00"), EUR,
                BEFORE_DEADLINE, PaymentRejection.AMOUNT_OR_CURRENCY_MISMATCH,
                SeatHoldStatus.PAYMENT_PENDING);
    }

    @Test
    void currencyMismatch_isRejectedAndConfirmThrows() {
        assertRejectedAndConfirmThrows(paymentPendingHold(), OWNER_ID, TOTAL, "USD",
                BEFORE_DEADLINE, PaymentRejection.AMOUNT_OR_CURRENCY_MISMATCH,
                SeatHoldStatus.PAYMENT_PENDING);
    }

    // --- payer ---

    @Test
    void otherPayer_isRejectedAndConfirmThrows() {
        assertRejectedAndConfirmThrows(paymentPendingHold(), OTHER_USER_ID, TOTAL, EUR,
                BEFORE_DEADLINE, PaymentRejection.NOT_HOLD_OWNER, SeatHoldStatus.PAYMENT_PENDING);
    }

    // --- several rules broken: first in order wins ---

    @Test
    void severalRulesBroken_firstRuleInOrderWins() {
        SeatHold expired = paymentPendingHold();
        expired.expire(AFTER_DEADLINE);
        // status beats amount and payer
        assertEquals(Optional.of(PaymentRejection.NOT_PAYMENT_PENDING),
                expired.checkPayment(OTHER_USER_ID, new BigDecimal("90.00"), EUR, BEFORE_DEADLINE));
        // status beats deadline, with a valid or an invalid payment
        assertEquals(Optional.of(PaymentRejection.NOT_PAYMENT_PENDING),
                expired.checkPayment(OWNER_ID, TOTAL, EUR, AFTER_DEADLINE));
        assertEquals(Optional.of(PaymentRejection.NOT_PAYMENT_PENDING),
                expired.checkPayment(OTHER_USER_ID, new BigDecimal("90.00"), EUR, AFTER_DEADLINE));

        SeatHold pending = paymentPendingHold();
        // deadline beats amount and payer
        assertEquals(Optional.of(PaymentRejection.PAYMENT_DEADLINE_PASSED),
                pending.checkPayment(OTHER_USER_ID, new BigDecimal("90.00"), EUR, AFTER_DEADLINE));
        // amount/currency beats payer
        assertEquals(Optional.of(PaymentRejection.AMOUNT_OR_CURRENCY_MISMATCH),
                pending.checkPayment(OTHER_USER_ID, TOTAL, "USD", BEFORE_DEADLINE));
    }

    // --- already confirmed ---

    @Test
    void alreadyConfirmed_confirmAgainIsIdempotentNoOp() {
        SeatHold hold = paymentPendingHold();
        hold.confirm(OWNER_ID, TOTAL, EUR, BEFORE_DEADLINE);

        assertDoesNotThrow(() -> hold.confirm(OWNER_ID, TOTAL, EUR, AFTER_DEADLINE));
        assertEquals(SeatHoldStatus.CONFIRMED, hold.getStatus());
        assertEquals(BEFORE_DEADLINE, hold.getConfirmedAt());
    }

    private static void assertRejectedAndConfirmThrows(SeatHold hold, UUID payerId,
                                                       BigDecimal amount, String currency,
                                                       Instant now, PaymentRejection expected,
                                                       SeatHoldStatus statusAfter) {
        assertEquals(Optional.of(expected), hold.checkPayment(payerId, amount, currency, now));

        PaymentNotAcceptedException thrown = assertThrows(PaymentNotAcceptedException.class,
                () -> hold.confirm(payerId, amount, currency, now));
        assertEquals(expected, thrown.getRejection());
        assertEquals(statusAfter, hold.getStatus());
        assertNull(hold.getConfirmedAt());
    }
}
