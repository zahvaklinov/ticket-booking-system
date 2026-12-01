package com.hari.bookingservice.seathold;

/**
 * Why a hold refuses a payment, as returned by {@link SeatHold#checkPayment}. Listed in the
 * order the rules are checked; the first broken rule wins.
 */
public enum PaymentRejection {
    NOT_PAYMENT_PENDING,
    PAYMENT_DEADLINE_PASSED,
    AMOUNT_OR_CURRENCY_MISMATCH,
    NOT_HOLD_OWNER
}
