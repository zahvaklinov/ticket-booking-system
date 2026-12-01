---
title: 'A verified payment confirms the booking'
type: feature
ticket: '1'
created: '2026-12-01'
status: built
baseline_revision: '4d3c9597b1852a8daa3662b4467fa8906b301801'
route: full
route_source: auto
risk: high
review: quick
review_source: pinned
lenses_ran: [quick]
review_loop_iteration: 1
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Payment Service publishes `PaymentSucceeded` on `payment.lifecycle.v1`, but booking-service ignores it, so a paid customer never gets a booking. `BookingConfirmationService.confirmFromPayment` exists but has no caller, does not check that the payment's customer owns the hold, and on a slipped seat leaves the hold CONFIRMED with some seats BOOKED and no booking.

**Approach:** Route `PaymentSucceeded` in booking's `PaymentLifecycleHandler` to `confirmFromPayment`, add the ownership check, and replace the partial-confirmation path with "verify all seats are still held first; if not, release the hold and its remaining seats and publish `BookingConfirmationFailed`" (§18 step 5, §14). Prove it with ITs per criterion plus a real Kafka round trip.

## Boundaries & Constraints

**Always:** consumer dedup (`ProcessedMessage`) and the confirmation run in one transaction; every refund-worthy failure returns `ConfirmationResult.failed` and writes `BookingConfirmationFailed` via `OutboxWriter` (never throw on those paths); time from the injected `Clock`; a `PaymentSucceeded` for an unknown hold still throws (retry → DLT).

**Never:** edit `SeatRepository.java`, `SeatHoldCreator.java`, `SeatHoldService.java` (owner off-limits — use their existing methods only); edit any existing Flyway migration; change `PaymentCancelled` handling or payment-service; add booking cancellation, refund consumers or event-update work (separate not-wired items).

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Paid hold (AC1) | PAYMENT_PENDING hold, user U, 2 seats = 100.00 EUR; `PaymentSucceeded` U, 100.00 EUR | 1 CONFIRMED booking, items = hold snapshots, seats BOOKED, hold CONFIRMED, 1 `BookingConfirmed` | none |
| Redelivery (AC2) | AC1 done; same envelope again, or new eventId same hold | still 1 booking, 1 `BookingConfirmed` | same eventId skipped by `ProcessedMessage`; new eventId short-circuits on `findBySourceHoldId` |
| Mismatch (AC3) | 90.00 EUR, or 100.00 USD | no booking, hold+seats unchanged | 1 `BookingConfirmationFailed` with paymentId |
| Not payable (AC4) | hold EXPIRED or RELEASED | no booking, no seat change | 1 `BookingConfirmationFailed` with paymentId |
| Other customer (AC5) | payload userId V ≠ hold user U | no booking, hold+seats unchanged | 1 `BookingConfirmationFailed` with paymentId |
| Slipped seat (AC6) | one hold seat no longer HELD by this hold | no booking, hold RELEASED, no seat of the hold BOOKED, seats it still held AVAILABLE | 1 `BookingConfirmationFailed` with paymentId |
| Unknown hold | holdId not found | nothing written | `SeatHoldNotFoundException` propagates → retry → DLT |
| Past payment deadline | hold still PAYMENT_PENDING but `paymentDeadlineAt` is before the Clock's now (sweep not yet run) | no booking, hold+seats unchanged (the sweeper expires it) | 1 `BookingConfirmationFailed` with paymentId |

**Decision (owner, 2026-12-01, review pass 1):** a PAYMENT_PENDING hold whose payment deadline has passed (`now` after `paymentDeadlineAt`, by the injected `Clock`, same boundary as the sweeper's `PaymentDeadlineAtBefore`) is not payable: refund, do not book. Closes the late-success "booking plus refund" case; a webhook landing just after the 5-minute window is refunded. Keep the reviewed implementation and add only this check and its tests (no revert-and-replan).

</frozen-after-approval>

## Code Map

- `booking-service/src/main/java/com/hari/bookingservice/messaging/PaymentLifecycleHandler.java` -- `@Transactional handle(envelope)`: dedup via `processedMessageRepository.existsById`, switch on `eventType` (only `PaymentCancelled` today), saves `ProcessedMessage` after. Add the `PaymentSucceeded` case here.
- `booking-service/src/main/java/com/hari/bookingservice/messaging/PaymentLifecycleConsumer.java` -- `@KafkaListener(payment.lifecycle.v1)` parses `EventEnvelope`, calls handler. No change.
- `booking-service/src/main/java/com/hari/bookingservice/messaging/events/PaymentCancelledPayload.java` -- pattern for a new `PaymentSucceededPayload`. Wire shape (payment-service `PaymentLifecyclePayload`): `paymentId, holdId, userId, amount (BigDecimal), currency`.
- `booking-service/src/main/java/com/hari/bookingservice/booking/BookingConfirmationService.java` -- `confirmFromPayment(paymentId, holdId, paidAmount, paidCurrency)`: existing-booking short-circuit → load hold (throws if missing) → status check → amount/currency check → `hold.confirm` → `seatRepository.bookSeatsForHold` → booking + items + `BookingConfirmed`. `failConfirmation` writes the failure event (uses `outbox/BookingConfirmationFailedPayload`, not the `outbox/events/` copy).
- `booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHold.java` -- `release()` only allows ACTIVE→RELEASED (used by user-initiated release in `SeatHoldService`; keep it so). `confirm()` precedes the bulk seat update because `@Modifying(clearAutomatically = true)` detaches the entity; `flushAutomatically` flushes pending entity changes first.
- `booking-service/src/main/java/com/hari/bookingservice/seat/SeatRepository.java` -- read-only use: `findAllById`, `bookSeatsForHold(holdId)`, `releaseSeatsForHold(holdId)` (HELD+active_hold_id=hold → AVAILABLE).
- `booking-service/src/main/java/com/hari/bookingservice/seat/Seat.java` -- `getStatus()`, `getActiveHoldId()`.
- `booking-service/src/main/java/com/hari/bookingservice/messaging/KafkaConsumerConfig.java` -- `DefaultErrorHandler`, 3 attempts, then DLT. No change.
- `booking-service/src/test/java/com/hari/bookingservice/booking/BookingConfirmationIT.java` -- existing service-level ITs with fixtures (`createSeat`, `createHold`, `countOutboxEvents`, TRUNCATE in `@BeforeEach`). Callers of `confirmFromPayment` here must get the new `userId` argument.
- `booking-service/src/test/java/com/hari/bookingservice/TestcontainersConfiguration.java` -- Postgres `@ServiceConnection`; existing ITs run without a Kafka broker.
- `booking-service/pom.xml` -- Testcontainers modules at 1.21.4, test scope.

## Tasks & Acceptance

**Execution:**
- [x] `booking-service/src/main/java/com/hari/bookingservice/messaging/events/PaymentSucceededPayload.java` -- new record `(UUID paymentId, UUID holdId, UUID userId, BigDecimal amount, String currency)` -- wire contract.
- [x] `booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHold.java` -- add `releaseAfterFailedConfirmation(Instant now)`: PAYMENT_PENDING→RELEASED (idempotent on RELEASED, otherwise `InvalidSeatHoldTransitionException`), sets `releasedAt` -- AC6 without widening user release.
- [x] `booking-service/src/main/java/com/hari/bookingservice/booking/BookingConfirmationService.java` -- add `UUID paidByUserId` parameter; after amount/currency check, fail when it differs from `hold.getUserId()`; before `hold.confirm`, load the hold items' seats and, if any is not (HELD and `activeHoldId == holdId`), call `hold.releaseAfterFailedConfirmation(now)` then `seatRepository.releaseSeatsForHold(holdId)` and return `failConfirmation`; if `bookSeatsForHold` still returns fewer than the item count, throw `IllegalStateException` (rollback + retry); update javadoc/comments -- AC5, AC6.
- [x] `booking-service/src/main/java/com/hari/bookingservice/messaging/PaymentLifecycleHandler.java` -- inject `BookingConfirmationService`; case `PaymentSucceeded` → parse payload, call `confirmFromPayment`, log outcome -- AC1–4 wiring.
- [x] `booking-service/src/test/java/com/hari/bookingservice/booking/BookingConfirmationIT.java` -- pass `userId` to existing calls; add `paymentFromAnotherCustomerIsRefundedNotBooked`, `holdWithASlippedSeatIsReleasedAndRefunded` (slip one seat by a JDBC update setting it AVAILABLE/`active_hold_id` NULL), `releasedHoldIsRefundedNotBooked`.
- [x] `booking-service/src/test/java/com/hari/bookingservice/messaging/PaymentSucceededHandlerIT.java` -- new, drives `PaymentLifecycleHandler.handle` with built envelopes: AC1 (2 seats 50+50), AC2 (same eventId, then new eventId), AC3 (amount, currency), AC4 (expired, released), AC5, AC6 — asserting booking count, seat/hold states, outbox counts and `paymentId` in failure payloads. Also unknown hold → throws and no `ProcessedMessage` row.
- [x] `booking-service/pom.xml` -- add `org.testcontainers:kafka` 1.21.4, test scope (owner-approved 2026-12-01).
- [x] `booking-service/src/test/java/com/hari/bookingservice/messaging/PaymentSucceededKafkaRoundTripIT.java` -- new; Postgres + Kafka (`org.testcontainers.kafka.KafkaContainer`, `apache/kafka` image) via `@ServiceConnection` or `@DynamicPropertySource`; publish a real JSON `PaymentSucceeded` envelope to `payment.lifecycle.v1` with a `KafkaTemplate`, await (poll ≤30 s) one CONFIRMED booking for the hold, seats BOOKED, one `BookingConfirmed` outbox row.
- [x] `booking-service/src/main/java/com/hari/bookingservice/booking/BookingConfirmationService.java` -- right after the PAYMENT_PENDING status check, fail with `failConfirmation` when `hold.getPaymentDeadlineAt()` is non-null and `clock.instant()` is after it; nothing else mutated -- owner decision, review pass 1.
- [x] `booking-service/src/test/java/com/hari/bookingservice/messaging/PaymentSucceededHandlerIT.java` -- add `paymentAfterTheDeadlineIsRefundedNotBooked` (reserve with a deadline in the past, keep PAYMENT_PENDING): no booking, hold PAYMENT_PENDING, seats HELD by the hold, 1 failure naming paymentId.
- [x] `AGENTS.md` -- delete the `PaymentSucceeded` → booking line from the not-wired list (story "On done").

**Acceptance Criteria:**
- Given the full booking-service suite, when `./mvnw -pl booking-service verify` runs, then all existing and new tests pass (no regression in `PaymentCancelled` release, expiry, concurrency, role ITs).

## Implementation Notes

- `PaymentSucceededKafkaRoundTripIT` uses `apache/kafka:3.8.1`, not compose's 3.9.0: with Testcontainers 1.21.4 the 3.9.0 image exits at startup ("advertised.listeners cannot use the nonroutable meta-address 0.0.0.0"). The topic is created with an AdminClient before the context starts.
- Orchestrator re-ran `./mvnw -pl booking-service verify` independently (2026-12-01): 46 ITs, 0 failures, BUILD SUCCESS. `RoleEnforcementIT` showed 1361 s only because the laptop entered Modern Standby mid-run (Windows Kernel-Power 506/507, 22:34:15–22:56:47 UTC); not caused by this change.

## Plan Change Log

## Review Triage Log

Pass 1 (quick lens), 2026-12-01 — high 0, medium 1, low 1, false 0, maybe-false 0.

| # | Finding | Verdict | Route | Evidence |
|---|---|---|---|---|
| 1 | `confirmFromPayment` books a PAYMENT_PENDING hold whose `paymentDeadlineAt` has passed; a late success (payment-service publishes `PaymentSucceeded` then `RefundRequested`) can then yield a booking AND a refund | medium | intent_gap | Confirmed: `StripeWebhookService` late-success branch publishes both events; payment-service's timeout (PT30M) publishes `PaymentFailed`, which booking ignores, so the hold is only freed by booking's own sweeper (PT5M deadline, 10 s sweep). Harm needs the sweep to lag the deadline by ~25 min (booking down/backlogged). A user-cancelled payment is safe: `PaymentCancelled` precedes the late success on the same key and expires the hold. The frozen intent (AC4) defines "not payable" by status only; whether a past-deadline PAYMENT_PENDING hold is payable is the owner's call. |
| 2 | The race branch (`bookSeatsForHold` short → throw → rollback → retry) has no test | low | rejected | Real gap, already disclosed in the build report; reaching it needs a seat change injected mid-transaction (new test seam). Unlikely in everyday use and the fix adds complexity, so rejected per triage rules; the pre-check path it falls back to is tested. |

## Design Notes

**Seat check before mutating, throw only on the race.** §18 step 5.5 says "verify all seats are still held" before booking. Doing it as a read (`findAllById` on the hold items' seat ids) means the slipped-seat path writes only what it intends (hold RELEASED, remaining seats AVAILABLE, failure event) and commits. If a seat slips between that read and `bookSeatsForHold`, the update count is short; throwing then rolls back everything including `ProcessedMessage`, so the Kafka retry re-runs and the pre-check takes the release-and-refund path. This keeps the outbox-must-survive rule (the failure event is written on the retry) without touching `SeatRepository`.

**Ordering around bulk updates.** As today, change the entity (`releaseAfterFailedConfirmation` / `confirm`) before the `@Modifying` query, which flushes it and then clears the persistence context.

**Check order** follows §18 step 5: existing booking → load hold → status → amount/currency → ownership → seats held. Existing-booking short-circuit stays first so a new-eventId redelivery returns the booking without re-validating.

## Verification

**Commands:**
- `./mvnw -pl booking-service verify -Dit.test=BookingConfirmationIT` -- expected: pass
- `./mvnw -pl booking-service verify -Dit.test=PaymentSucceededHandlerIT` -- expected: pass
- `./mvnw -pl booking-service verify -Dit.test=PaymentSucceededKafkaRoundTripIT` -- expected: pass
- `./mvnw -pl booking-service verify` -- expected: BUILD SUCCESS, all ITs green

### Test evidence

| Criterion | Test(s) | What it asserts | Command to run it | Last result |
|---|---|---|---|---|
| 1 Paid hold becomes a booking | `PaymentSucceededHandlerIT#paidHoldBecomesABooking` | 1 CONFIRMED booking, items = hold snapshots, both seats BOOKED, hold CONFIRMED, 1 `BookingConfirmed` | `./mvnw -pl booking-service verify -Dit.test=PaymentSucceededHandlerIT` | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| 2 Redelivery creates nothing twice | `PaymentSucceededHandlerIT#redeliveryWithSameEventIdCreatesNothingTwice`, `#redeliveryWithNewEventIdCreatesNothingTwice` | still 1 booking, 1 `BookingConfirmed` | same | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| 3 Amount or currency mismatch | `PaymentSucceededHandlerIT#amountMismatchIsRefundedNotBooked`, `#currencyMismatchIsRefundedNotBooked` | no booking, hold PAYMENT_PENDING, seats HELD, 1 failure naming paymentId | same | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| 4 Hold no longer payable | `PaymentSucceededHandlerIT#expiredHoldIsRefundedNotBooked`, `#releasedHoldIsRefundedNotBooked` | no booking, seats unchanged, 1 failure naming paymentId | same | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| 5 Someone else's hold | `PaymentSucceededHandlerIT#paymentFromAnotherCustomerIsRefundedNotBooked`, `BookingConfirmationIT#paymentFromAnotherCustomerIsRefundedNotBooked` | no booking, hold+seats unchanged, 1 failure naming paymentId | same / `-Dit.test=BookingConfirmationIT` | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| 6 No partial confirmation | `PaymentSucceededHandlerIT#holdWithASlippedSeatIsReleasedAndRefunded`, `BookingConfirmationIT#holdWithASlippedSeatIsReleasedAndRefunded` | no booking, hold RELEASED, no hold seat BOOKED, still-held seats AVAILABLE, 1 failure naming paymentId | same | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| Owner decision: past payment deadline | `PaymentSucceededHandlerIT#paymentAfterTheDeadlineIsRefundedNotBooked` | PAYMENT_PENDING hold past its deadline: no booking, hold+seats unchanged, 1 failure naming paymentId | `./mvnw -pl booking-service verify -Dit.test=PaymentSucceededHandlerIT` | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
| High-risk: Kafka round trip | `PaymentSucceededKafkaRoundTripIT#paymentSucceededOnKafkaProducesTheBooking` | real envelope on `payment.lifecycle.v1` → booking of AC1 | `./mvnw -pl booking-service verify -Dit.test=PaymentSucceededKafkaRoundTripIT` | pass (2026-12-01, orchestrator re-run after review fix: full `./mvnw -pl booking-service verify`, 47 ITs, BUILD SUCCESS) |
