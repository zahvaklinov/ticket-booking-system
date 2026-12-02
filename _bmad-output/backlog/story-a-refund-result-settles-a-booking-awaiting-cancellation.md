---
id: 2
type: story
title: "A refund result settles a booking awaiting cancellation"
refined: true
hitl: false
risk: high
---

# A refund result settles a booking awaiting cancellation

## Description

When Payment Service publishes `RefundSucceeded` or `RefundFailed`, Booking Service settles the booking whose customer asked to cancel: a successful refund cancels the booking and frees its seats; a failed refund keeps both and is counted. Today nobody consumes these events, so a booking awaiting cancellation would never finish. Refunds that compensate a failed confirmation have no booking and need no change. The cancellation request itself (endpoint and `BookingCancellationRequested`) is the next story.

## Requirements

1. **Refund success completes the cancellation** (requirements §20 steps 7–10)
   **Given** a booking in CANCELLATION_PENDING for hold H with two BOOKED seats
   **When** a `RefundSucceeded` for hold H arrives on `payment.lifecycle.v1`
   **Then** the booking is CANCELLED with its cancellation time set
   **And** both seats are AVAILABLE and can be held again
   **And** one `BookingCancelled` naming the booking is published on `booking.lifecycle.v1`

2. **Redelivery changes nothing twice** (§16 Kafka consumers; §30 "refund success arrives more than once")
   **Given** criterion 1 has happened and one of the freed seats is now held by another customer
   **When** the same `RefundSucceeded` is delivered again, with the same event id or with a new event id for the same hold
   **Then** the booking is still CANCELLED, there is still exactly one `BookingCancelled`
   **And** the other customer's hold on the seat is untouched

3. **Refund failure keeps the booking and its seats** (§20 "If refund fails"; §31 Refund fails)
   **Given** a booking in CANCELLATION_PENDING for hold H with two BOOKED seats
   **When** a `RefundFailed` for hold H arrives
   **Then** the booking stays CANCELLATION_PENDING, both seats stay BOOKED, and nothing is published
   **And** Booking Service's count of failed refunds for bookings awaiting cancellation rises by one
   **And** a later `RefundSucceeded` for hold H completes the cancellation as in criterion 1

4. **A compensation refund needs no booking change** (§19)
   **Given** a hold that has no booking (its confirmation failed, or the payment succeeded late)
   **When** a `RefundSucceeded` or a `RefundFailed` for that hold arrives
   **Then** no booking, hold or seat changes, nothing is published, and the message is processed without retry

5. **A refund for a booking that never asked to cancel is not hidden** (owner decision 2026-12-02)
   **Given** a CONFIRMED booking for hold H
   **When** a `RefundSucceeded` or a `RefundFailed` for hold H arrives
   **Then** the booking stays CONFIRMED, its seats stay BOOKED, and nothing is published
   **And** the message is retried and then dead-lettered, never acknowledged silently

6. **A refund for an unknown hold is not hidden** (owner decision 2026-12-02; same rule as story 1 for `PaymentSucceeded`)
   **Given** no hold H exists
   **When** a `RefundSucceeded` or a `RefundFailed` for hold H arrives
   **Then** nothing changes and nothing is published
   **And** the message is retried and then dead-lettered, never acknowledged silently

## Boundaries

- Must not change: `PaymentSucceeded` confirmation and `PaymentCancelled` release behave as today.
- Must not change: no seat is freed while its booking is CONFIRMED or CANCELLATION_PENDING (§20 "seats are released only after refund success").
- Must not change: hold creation and seat claiming (owner off-limits area).
- Out of scope: the cancellation endpoint, the 24-hour deadline check and the `BookingCancellationRequested` producer (next story); cancelling bookings when an event is cancelled.

## References

- requirements — docs/requirements.md, §20 Cancellation and Refund Rules; §19 Payment Success After Hold Failure; §16 Idempotency, Kafka consumers; §15 Booking states; §25 Example events, Message keys, Event envelope; §30 Concurrency critical scenarios; §31 Refund fails
- project context — AGENTS.md, Known pitfalls (not-wired map)

## Notes

- Decision (2026-12-02): keep the agreed order — this story handles refund results only; the cancellation endpoint and `BookingCancellationRequested` producer are the next story. Until then the tests put a booking into CANCELLATION_PENDING directly.
- Decision (2026-12-02): on `RefundFailed` Booking Service changes nothing and records a failed-refund count plus a log line; Payment Service already retries the refund.
- Decision (2026-12-02): a `RefundSucceeded` for a CONFIRMED booking is retried and dead-lettered so someone reconciles it by hand (criterion 5).
- Decision (2026-12-02): a `RefundFailed` for a CONFIRMED booking and any refund result for an unknown hold are dead-lettered too (criteria 5 and 6).
- Known gap, accepted (2026-12-02): when Stripe rejects a refund request outright, Payment Service marks the payment REFUND_FAILED but publishes no `RefundFailed`, so criterion 3's count misses those failures and a booking whose refund retries run out stays CANCELLATION_PENDING unnoticed by Booking Service. Logged as a payment-service follow-up in `_bmad-output/deferred-work.md`.
- Decision (2026-12-02): `RefundSucceeded` / `RefundFailed` carry the payment, hold, customer, amount and currency but no booking id and no reason; the booking is found by its hold.
- Decision (2026-12-02): `BookingCancelled` carries the booking, hold, event and customer, keyed by booking id, in the same envelope as the other booking events.
- Decision (2026-12-02): risk high — a wrong build frees seats that are still sold (overselling) or keeps seats after the customer got their money back.
- Decision (2026-12-02): high-risk extra check beyond the criteria — an automated round trip: a real `RefundSucceeded` envelope published to Kafka in a test container reaches the consumer and produces the cancellation of criterion 1.
- Freeing a booking's seats needs a new seat update (today's release only frees HELD seats of a live hold). If it lands in `booking-service/.../seat/SeatRepository.java`, the guard asks the owner first — expected.
- On done: delete the `RefundSucceeded` / `RefundFailed` line from AGENTS.md's not-wired list.
