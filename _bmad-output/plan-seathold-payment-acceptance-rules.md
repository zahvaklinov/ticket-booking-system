---
title: 'Move the payment-acceptance rules into the SeatHold aggregate'
type: refactor
ticket: ''
created: '2026-12-01'
status: built
baseline_revision: 'af70af3ed7175f805b4dc815478b260ef1871830'
route: full
route_source: auto
risk: high
review: quick
review_source: pinned
lenses_ran: [quick]
review_loop_iteration: 0
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `SeatHold.confirm(now)` only guards the status. The rules that decide whether a payment may confirm a hold (still PAYMENT_PENDING, payment deadline not passed, amount and currency match, payer owns the hold) live in `BookingConfirmationService.confirmFromPayment` and hold only because it is the single caller; any other code path could confirm a hold with no matching payment.

**Approach:** Give `SeatHold` a non-throwing `checkPayment(payerId, amount, currency, now)` that returns a typed rejection, and make `confirm(payerId, amount, currency, now)` re-run it and throw on violation. The service asks first, turns a rejection into `BookingConfirmationFailed` exactly as today, then confirms. Agreed shape: second entry of `_bmad-output/deferred-work.md` (owner, 2026-12-01).

**Success signal:** no behaviour change — every existing booking-service IT passes unchanged, and new `SeatHold` unit tests prove each rule and that `confirm` refuses a non-matching payment.

## Boundaries & Constraints

**Always:** no observable change: same check order, same `BookingConfirmationFailed` reason texts, same outcomes; rejections never throw from `checkPayment` (the failure event must commit); time comes from the caller (service passes `clock.instant()`); amounts compared with `compareTo`.

**Never:** move the existing-booking short-circuit or the seat-still-held check into the entity (they need other tables); edit `SeatRepository.java`, `SeatHoldCreator.java`, `SeatHoldService.java` or any migration; change the double-payment behaviour (first entry of `deferred-work.md`, separate work); use a free-text string as the rejection type.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Acceptable payment | PAYMENT_PENDING, deadline ≥ now, amount/currency equal (any scale), payer = owner | `checkPayment` empty; `confirm` sets CONFIRMED + `confirmedAt` | none |
| Wrong status | ACTIVE, EXPIRED or RELEASED | rejection `NOT_PAYMENT_PENDING` | `confirm` throws |
| Deadline passed | PAYMENT_PENDING, now after `paymentDeadlineAt` | `PAYMENT_DEADLINE_PASSED` | `confirm` throws |
| Deadline exactly now | now equals `paymentDeadlineAt` | accepted (same boundary as the sweeper) | none |
| Amount or currency | 90.00 vs 100.00, or USD vs EUR | `AMOUNT_OR_CURRENCY_MISMATCH` | `confirm` throws |
| Other payer | payer ≠ `userId` | `NOT_HOLD_OWNER` | `confirm` throws |
| Several rules broken | e.g. expired status and wrong amount | first rule in order wins: status → deadline → amount/currency → owner | — |
| Already confirmed | CONFIRMED, `confirm` called again | no-op (idempotent, as today) | none |

</frozen-after-approval>

## Code Map

- `booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHold.java` -- `confirm(Instant now)` today: CONFIRMED → return; not PAYMENT_PENDING → `InvalidSeatHoldTransitionException`; else CONFIRMED + `confirmedAt`. Fields used: `status`, `paymentDeadlineAt` (nullable), `totalAmount`, `currency`, `userId`. Pattern for state guards: `release`, `expire`, `releaseAfterFailedConfirmation`.
- `booking-service/src/main/java/com/hari/bookingservice/booking/BookingConfirmationService.java` -- `confirmFromPayment`: four inline checks (status, deadline, amount/currency, owner) each `return failConfirmation(paymentId, hold, "<reason>")`; later `hold.confirm(now)` before `seatRepository.bookSeatsForHold` (must stay before it — `clearAutomatically` detaches the entity). Reason texts to keep verbatim: `"hold is " + status + ", expected PAYMENT_PENDING"`, `"payment deadline " + deadline + " has passed"`, `"payment " + amount + " " + currency + " does not match hold total " + total + " " + holdCurrency`, `"payment was made by user " + payer + " but the hold belongs to another user"`.
- `booking-service/src/main/java/com/hari/bookingservice/seathold/exceptions/InvalidSeatHoldTransitionException.java` -- pattern for a new exception.
- `hold.confirm(` has exactly one caller (the service); no test calls it.
- Unit tests: booking-service has none yet; Surefire runs `*Test` with `-Duser.timezone=UTC`; `spring-boot-starter-test` provides JUnit 5. Pattern: `event-service` `EventTest`.
- Safety net, unchanged: `booking-service/src/test/java/com/hari/bookingservice/booking/BookingConfirmationIT.java`, `.../messaging/PaymentSucceededHandlerIT.java`, `.../messaging/PaymentSucceededKafkaRoundTripIT.java`.

## Tasks & Acceptance

**Execution:**
- [x] `booking-service/src/main/java/com/hari/bookingservice/seathold/PaymentRejection.java` -- new enum `NOT_PAYMENT_PENDING, PAYMENT_DEADLINE_PASSED, AMOUNT_OR_CURRENCY_MISMATCH, NOT_HOLD_OWNER` -- typed rejection.
- [x] `booking-service/src/main/java/com/hari/bookingservice/seathold/exceptions/PaymentNotAcceptedException.java` -- new runtime exception carrying the hold id and `PaymentRejection` -- thrown by `confirm`.
- [x] `booking-service/src/main/java/com/hari/bookingservice/seathold/SeatHold.java` -- add `Optional<PaymentRejection> checkPayment(UUID payerId, BigDecimal amount, String currency, Instant now)` in the matrix order; replace `confirm(Instant)` with `confirm(UUID payerId, BigDecimal amount, String currency, Instant now)`: CONFIRMED → return; rejection → throw `PaymentNotAcceptedException`; else CONFIRMED + `confirmedAt = now`.
- [x] `booking-service/src/main/java/com/hari/bookingservice/booking/BookingConfirmationService.java` -- replace the four inline checks with one `hold.checkPayment(...)` call and a switch mapping each rejection to its existing reason text; call the new `confirm(...)` at the same place; update javadoc.
- [x] `booking-service/src/test/java/com/hari/bookingservice/seathold/SeatHoldTest.java` -- new plain JUnit test, one test per matrix row (build holds with the public constructor, `reserveForPayment`, `expire`, `release`; fixed `Instant`s).

**Acceptance Criteria:**
- Given the full booking-service suite, when `./mvnw -pl booking-service verify` runs, then `SeatHoldTest` and every existing IT pass with no IT edited.

## Implementation Notes

- Orchestrator re-ran `./mvnw -pl booking-service verify` independently (2026-12-01): `SeatHoldTest` 11/11, 47 ITs, 0 failures, BUILD SUCCESS; `git diff af70af3 --stat` on the `booking` and `messaging` IT folders is empty. `clock.instant()` is now read once before the checks instead of twice; no observable effect with the injected Clock.
- After the review patches (2 unit-test gaps): orchestrator re-ran `./mvnw -pl booking-service verify` (2026-12-01): `SeatHoldTest` 12/12, 47 ITs, 0 failures, BUILD SUCCESS.

## Plan Change Log

## Review Triage Log

Pass 1 (quick lens), 2026-12-01 — high 0, medium 0, low 2, false 0, maybe-false 0.

| # | Finding | Verdict | Route | Evidence |
|---|---|---|---|---|
| 1 | `SeatHoldTest` never breaks status and deadline together, so swapping the first two checks in `checkPayment` passes every test | low | patch | Confirmed: every status test uses `BEFORE_DEADLINE`; a swap would change the `BookingConfirmationFailed` reason for an expired hold paid late. Fix: one assertion (EXPIRED hold checked at `AFTER_DEADLINE` → `NOT_PAYMENT_PENDING`). |
| 2 | The `paymentDeadlineAt == null` branch of `checkPayment` is untested | low | patch | Confirmed: `reserveForPayment(Instant)` accepts null and every test passes `DEADLINE`; deleting the null guard fails no test. Fix: one test (PAYMENT_PENDING with null deadline, checked well after `DEADLINE` → accepted). |

## Design Notes

**Enum, with reason texts in the service.** The rejection is a plain enum; the service owns the wording because the text is part of the `BookingConfirmationFailed` payload and must not change. A sealed type would only earn its keep if rejections carried data the service needs; they don't.

**`confirm` re-checks rather than trusts.** Calling `checkPayment` inside `confirm` duplicates one cheap evaluation per confirmation; that is the point — the entity refuses even when a caller forgets to ask.

```java
Optional<PaymentRejection> rejection = hold.checkPayment(payerId, amount, currency, now);
if (rejection.isPresent()) return failConfirmation(paymentId, hold, reasonFor(rejection.get(), hold, ...));
...
hold.confirm(payerId, amount, currency, now);   // still before bookSeatsForHold
```

## Verification

**Commands:**
- `./mvnw -pl booking-service test -Dtest=SeatHoldTest` -- expected: pass, one test per matrix row
- `./mvnw -pl booking-service verify` -- expected: BUILD SUCCESS; all existing ITs pass unchanged
- `git diff <baseline> --stat -- booking-service/src/test/java/com/hari/bookingservice/booking booking-service/src/test/java/com/hari/bookingservice/messaging` -- expected: empty (no IT edited)
