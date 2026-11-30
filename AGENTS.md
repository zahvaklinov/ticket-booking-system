<!-- bmad:context -->
<!-- Verified 2026-11-30 against 4d7add4. Managed by bmad-project-context; edits inside this block are replaced on refresh. Keep anything you want preserved outside the markers. -->

## ticket-booking-system

Microservices ticketing backend: assigned seats, atomic multi-seat holds, Stripe payments, Kafka integration events. Java 17, Spring Boot 4.1, Maven, PostgreSQL 16 per service, Flyway, Kafka with transactional outbox, Testcontainers. Four independent Maven projects (event, booking, identity, payment); Preference/Notification services, Redis and a gateway are not built. Requirements and domain rules: `docs/requirements.md`. Planning output and tickets: `_bmad-output/`. AI-setup state: `docs/ai-setup/progress.md`.

## Policy

- Commit only to `master` (the only branch) and only after the owner approves that commit; ask again before every push. Never force-push or rewrite pushed history.
- Never edit, rename or delete an existing Flyway migration (`*/src/main/resources/db/migration/V*`) — they are applied; add the next `V<n>__*.sql` instead. This includes the misnamed `V2__add_refund_submitted_at.sql.sql` in payment-service.
- Ask the owner before changing the seat-claim core: the conditional `UPDATE ... WHERE status = 'AVAILABLE'` in `booking-service/.../seat/SeatRepository.java`, hold creation and idempotency recovery in `.../seathold/SeatHoldCreator.java` and `SeatHoldService.java`.
- Ask the owner before changing security or Stripe webhook code: any `config/SecurityConfig.java`, `identity-service/.../jwt/`, `payment-service/.../webhook/`.
- The three rules above are enforced by `.claude/hooks/guard-offlimits.mjs` (deny or ask). A guard denial is deliberate: stop and ask the owner; never route around it with another tool or a shell command. Tests: `node --test .claude/hooks/guard-offlimits.test.mjs`.
- Never print, log or commit a secret; name the file and the problem instead. Stripe keys come only from `STRIPE_SECRET_KEY` / `STRIPE_WEBHOOK_SECRET`; the JWT signing key stays in gitignored `identity-service/keys/`.
- Follow `docs/requirements.md` strictly; propose any deviation as a labelled alternative and wait for the owner's approval (§39).
- Agents implement the work end to end; the owner reviews and signs off (§37).

## Where things are

- Before changing a state transition, an integration event, a topic or an endpoint contract, read the matching section of `docs/requirements.md` (§12–20 booking/payment, §25–26 Kafka/outbox, §24 security, §29 time). For existing endpoints the code is authoritative; the document's APIs are suggestions.
- Code: `<svc>/src/main/java/com/hari/<svc without dash>/`; outbox in `outbox/`, Kafka consumers and `ProcessedMessage` dedup in `messaging/`, migrations in `src/main/resources/db/migration/`.
- Ports: event 8080, booking 8081, identity 8083, payment 8084. Postgres 5433–5436, Kafka 9092 and Kafka UI 8090 come from root `docker-compose.yml`.
- Topics: `event.lifecycle.v1`, `booking.lifecycle.v1`, `payment.lifecycle.v1`. Synchronous calls: booking → event (`:8080`), payment → booking `/internal/seat-holds/...` (`:8081`).

## Running and verifying

- Verify: `./mvnw verify` from the repo root (PowerShell: `.\mvnw.cmd verify`) builds and tests all four services, ~8 minutes. Use the root wrapper; there is no global `mvn` here.
- While iterating, build one service: `./mvnw -pl booking-service verify`; one IT class: `./mvnw -pl booking-service verify -Dit.test=SeatHoldConcurrencyIT`; one unit class: `./mvnw -pl event-service test -Dtest=EventTest`.
- Start Docker Desktop first. `*IT` = Testcontainers integration tests (Failsafe, run by `verify` only, not `test`); `*Test` = unit tests.
- Keep `-Duser.timezone=UTC` in each service's `argLine` and `spring-boot.run.jvmArguments` — without it the JDBC driver sends the Windows-derived `Europe/Kiev`, which `postgres:16` rejects.
- Running payment-service locally needs `STRIPE_SECRET_KEY` and `STRIPE_WEBHOOK_SECRET`; its tests use dummy values.

## Conventions that differ from defaults

- Read time from the injected `Clock` (`common/ClockConfig.java`), never `Instant.now()`, so tests control time.
- Publish integration events only via `OutboxWriter.write(...)` inside the domain transaction; never send to Kafka directly.
- Kafka consumers record `ProcessedMessage` in the same transaction as their effect; delivery is at-least-once.
- Concurrency tests: no `@Transactional` on the test class (clean up with `TRUNCATE`) plus a `CountDownLatch` start gate — a transactional test never contends.
- Where an outbox event must survive a failed operation, return a result instead of throwing (`ConfirmationResult` in `BookingConfirmationService`).
- Reference another service's entities by ID only: no cross-service foreign key, join or table access.

## Known pitfalls

- Agents here lost track of what existed after context compaction. Before adding code, search for an existing class or handler; before calling code, confirm it exists.
- Not wired yet — do not assume these flows work end to end; delete a line when its flow lands:
  - `PaymentSucceeded` → booking: no consumer. `BookingConfirmationService.confirmFromPayment` has no production caller despite its javadoc; booking's `PaymentLifecycleHandler` handles only `PaymentCancelled`.
  - Booking cancellation: `Booking.requestCancellation` exists, but there is no endpoint and no `BookingCancellationRequested` producer (payment-service already consumes it).
  - `RefundSucceeded` / `RefundFailed`: produced by payment-service, consumed by nobody.
  - Event update: no endpoint and `EventUpdated` is never produced (booking already consumes it); booking's `/internal/bookings/by-event/{id}/summary` has no caller.
  - Preference Service, Notification Service, Redis, gateway: not started.
- Use `booking-service/.../outbox/BookingConfirmationFailedPayload.java`; the copy in `outbox/events/` is unused.
- Commit `f6796fe`'s message is copied from `514435d`; read its diff instead (refunds, timeout sweeper, lifecycle consumers).

<!-- /bmad:context -->
