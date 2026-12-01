package com.hari.bookingservice.seathold.exceptions;

import com.hari.bookingservice.seathold.PaymentRejection;

import java.util.UUID;

public class PaymentNotAcceptedException extends RuntimeException {

    private final UUID holdId;
    private final PaymentRejection rejection;

    public PaymentNotAcceptedException(UUID holdId, PaymentRejection rejection) {
        super("Seat hold " + holdId + " does not accept the payment: " + rejection);
        this.holdId = holdId;
        this.rejection = rejection;
    }

    public UUID getHoldId() { return holdId; }
    public PaymentRejection getRejection() { return rejection; }
}
