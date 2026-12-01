package com.hari.bookingservice.messaging.events;

import java.math.BigDecimal;
import java.util.UUID;

/** Wire shape of payment-service's PaymentSucceeded payload on payment.lifecycle.v1. */
public record PaymentSucceededPayload(UUID paymentId, UUID holdId, UUID userId,
                                      BigDecimal amount, String currency) {}
