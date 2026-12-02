# Deferred work

## Payment Service publishes `RefundFailed` when Stripe rejects a refund request

- Logged: 2026-12-02, from the ticket check of story 2 ([A refund result settles a booking awaiting cancellation](backlog/story-a-refund-result-settles-a-booking-awaiting-cancellation.md)).
- Gap: when Stripe rejects the refund request itself, payment-service marks the payment REFUND_FAILED but writes no `RefundFailed` to the outbox. Only refund failures that arrive by webhook publish one. Booking Service's failed-refund count therefore misses these failures. Once the refund retries run out, the booking stays CANCELLATION_PENDING and nobody outside payment-service is told.
- Where: payment-service `refund/` (refund submission), not the guarded `webhook/`.
- Open question for the owner: publish on every failed attempt, or only once retries are exhausted?
