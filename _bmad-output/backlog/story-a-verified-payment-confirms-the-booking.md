---
id: 1
type: story
title: "A verified payment confirms the booking"
refined: true
hitl: false
risk: high
---

# A verified payment confirms the booking

## Description

When Payment Service publishes `PaymentSucceeded`, Booking Service turns the paid hold into a confirmed booking, or, when it cannot, publishes `BookingConfirmationFailed` so the customer is refunded. Today nothing consumes `PaymentSucceeded`, so a paid customer never gets a booking; this closes the core purchase path.

## Requirements

1. **Paid hold becomes a booking** (requirements §18 step 5)
   **Given** a hold in PAYMENT_PENDING for customer U with two seats totalling 100.00 EUR
   **When** a `PaymentSucceeded` for that hold, customer U, 100.00 EUR arrives on `payment.lifecycle.v1`
   **Then** one CONFIRMED booking exists for the hold, with booking items equal to the hold's price snapshots
   **And** both seats are BOOKED, the hold is CONFIRMED, and one `BookingConfirmed` is published on `booking.lifecycle.v1`

2. **Redelivery creates nothing twice** (§16 Booking confirmation)
   **Given** criterion 1 has happened
   **When** the same `PaymentSucceeded` is delivered again, with the same event id or with a new event id for the same hold
   **Then** there is still exactly one booking and exactly one `BookingConfirmed`

3. **Amount or currency mismatch is refunded, not booked** (§18 step 5, §19)
   **Given** a hold in PAYMENT_PENDING totalling 100.00 EUR
   **When** a `PaymentSucceeded` for 90.00 EUR, or for 100.00 in another currency, arrives
   **Then** no booking exists and the hold and its seats are unchanged
   **And** one `BookingConfirmationFailed` naming the payment is published

4. **A hold that is no longer payable is refunded, not booked** (§19)
   **Given** a hold that is EXPIRED or RELEASED
   **When** a `PaymentSucceeded` for it arrives
   **Then** no booking exists, no seat changes, and one `BookingConfirmationFailed` naming the payment is published

5. **Payment for someone else's hold is refunded, not booked** (§18 step 5.4, §24)
   **Given** a hold in PAYMENT_PENDING for customer U
   **When** a `PaymentSucceeded` for that hold names customer V
   **Then** no booking exists, the hold and seats are unchanged, and one `BookingConfirmationFailed` naming the payment is published

6. **No partial confirmation** (§14 "A hold cannot be partially confirmed", §15)
   **Given** a hold in PAYMENT_PENDING where one of its seats is no longer held by it
   **When** a matching `PaymentSucceeded` arrives
   **Then** no booking exists, the hold is RELEASED, and no seat of the hold is BOOKED
   **And** every seat the hold still held is AVAILABLE again
   **And** one `BookingConfirmationFailed` naming the payment is published

## Boundaries

- Must not change: `PaymentCancelled` still releases the hold.
- Must not change: a `PaymentSucceeded` for a hold that does not exist is retried and then dead-lettered, never acknowledged silently.
- Must not change: a late success (payment already refunding) still results in exactly one refund; payment-service ignores the extra `BookingConfirmationFailed`.
- Must not change: hold creation and seat claiming (owner off-limits area).

## References

- requirements — docs/requirements.md, §18 Payment Flow step 5; §16 Idempotency, Booking confirmation; §19; §14 Hold rules; §15 Booking rules; §24 Security rules; §25 Event envelope
- project context — AGENTS.md, Known pitfalls (not-wired map)

## Notes

- Source conflict: §14 "A hold cannot be partially confirmed" vs code — when fewer seats get booked than the hold holds, the hold stays CONFIRMED and the booked seats stay BOOKED with no booking (criterion 6).
- Decision (2026-11-30): fix it in this story; a hold whose seat slipped away ends RELEASED and its remaining seats return to AVAILABLE.
- Source conflict: §18 step 5.4 "verifies hold ownership" vs code — confirmation does not compare the payment's customer with the hold's (criterion 5).
- Decision (2026-11-30): keep the ownership check in this story.
- Decision (2026-11-30): risk high — a wrong build charges customers without a booking or books seats without verified payment.
- Decision (2026-11-30): high-risk extra check beyond the criteria — an automated round trip: a real `PaymentSucceeded` envelope published to Kafka in a test container reaches the consumer and produces the booking of criterion 1.
- Decision (2026-12-01): approved a new test-scoped dependency in booking-service for that round trip, `org.testcontainers:kafka` 1.21.4 (same version as the existing Testcontainers modules).
- On done: delete the `PaymentSucceeded` line from AGENTS.md's not-wired list.
