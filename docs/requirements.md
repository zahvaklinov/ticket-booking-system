# Event Ticket System — Requirements and Domain Rules

> Owner's finalized requirements. Section numbers are stable references (`AGENTS.md` cites them); §2 was removed on purpose.
> Where this document and existing code disagree on an endpoint shape, the code is authoritative — the APIs in §28 are suggestions.

## 1. Purpose of This Document

This document provides the complete project context, finalized requirements, architectural decisions, domain rules, and implementation constraints for AI agents working on this project.

Agents implement the work. The owner reviews and signs off.

---

## 3. Project Goal

Build a backend Event Ticket System using microservices where users can:

- register and authenticate
- browse events
- filter events
- inspect assigned seats
- temporarily hold seats
- pay for held seats using Stripe
- receive a confirmed booking after verified payment
- cancel eligible bookings
- receive email notifications
- configure preferred event categories

Administrators can:

- create events
- update events
- publish events
- cancel events
- archive events
- create assigned seats through an API
- configure multiple seat price tiers

---

## 4. Required Technologies

- Spring Boot for all backend services
- PostgreSQL as the primary database
- Spring Data JPA with Hibernate as ORM
- Kafka for asynchronous service communication
- Redis for event search and event-detail caching
- Stripe PaymentIntents for card payments
- JWT for authentication and authorization
- Email notifications
- Database migrations, preferably Flyway or Liquibase
- Logs and metrics for monitoring

---

## 5. High-Level Architecture

Initial services:

1. Identity Service
2. Event Service
3. Booking Service
4. Payment Service
5. Preference Service
6. Notification Service

Supporting infrastructure:

- PostgreSQL
- Kafka
- Redis
- Stripe
- local SMTP testing tool such as Mailpit
- observability tooling
- API Gateway later, after the individual services work

Do not introduce unnecessary infrastructure prematurely. Service discovery, centralized configuration, Kubernetes, tracing infrastructure, and a gateway should be introduced only when the core services and flows are stable.

---

## 6. Service Ownership Rules

Each service owns its own data.

A service must not directly query or modify another service's tables.

For local development, one PostgreSQL server may host separate databases or schemas, but each service must have:

- separate logical ownership
- separate migration history
- separate database credentials where practical
- no cross-service foreign keys
- no cross-service joins

References to entities owned by another service are stored as identifiers only.

Examples:

- Booking Service stores `event_id` but has no database foreign key to Event Service.
- Notification Service stores `booking_id` but has no database foreign key to Booking Service.
- Preference Service stores `category_id` but has no database foreign key to Event Service.
- Services derive `user_id` from the JWT subject.

---

## 7. Consistency Model

### Strong consistency is required for:

- claiming seats
- preventing double booking
- releasing seats
- confirming bookings
- cancelling bookings
- booking idempotency
- hold idempotency
- seat ownership
- payment state inside Payment Service
- outbox creation in the same transaction as domain state changes

### Eventual consistency is acceptable for:

- email notifications
- event price projections
- preference projections
- cached event search results
- cached event details
- Kafka-based integration events
- notification delivery status
- secondary read models

Strongly consistent operations should remain inside one service and one PostgreSQL transaction.

Do not attempt to create distributed database transactions across services, Kafka, or Stripe.

---

## 8. Event Service

### Responsibilities

- create events
- update events
- publish events
- cancel events
- archive events
- retrieve event details
- search and filter events
- own categories
- maintain searchable price-tier projections
- cache event details
- cache filtered event searches
- publish event lifecycle messages through an outbox

### Authoritative data

- Event
- Category
- EventPriceTier projection
- Event outbox records

### Event states

- `DRAFT`
- `PUBLISHED`
- `CANCELLED`
- `ARCHIVED`

### Event rules

- Only `PUBLISHED` events can be booked.
- A draft event is not publicly bookable.
- Published events may update descriptive fields.
- Once bookings exist, the following changes are restricted:
  - seat layout
  - event currency
  - event start time
- Physical deletion should generally not be used.
- A delete-like administrative operation should map to cancellation or archival.
- Event cancellation should trigger downstream booking, refund, and notification workflows.
- Sold-out is not an Event lifecycle state.
- Sold-out status is derived from Booking Service seat availability.

### Suggested Event fields

- `id`
- `title`
- `description`
- `category_id`
- `location`
- `venue_name`
- `venue_timezone`
- `start_time_utc`
- `end_time_utc`
- `booking_opens_at_utc`
- `booking_closes_at_utc`
- `currency`
- `status`
- `created_at`
- `updated_at`
- `version`

Currency is fixed to EUR for the initial project.

### Categories

Suggested fields:

- `id`
- `name`
- `created_at`
- `updated_at`

Category name should be unique.

---

## 9. Event Price Filtering

The requirements must be followed strictly:

> Users can filter events by price range.

An event matches a requested range when at least one configured seat price falls inside that range.

Bounds are inclusive:

- `price >= minPrice`
- `price <= maxPrice`

Both bounds are optional.

Examples:

- only `minPrice`: match prices greater than or equal to it
- only `maxPrice`: match prices less than or equal to it
- both: match prices inside the inclusive interval
- neither: do not apply price filtering

The Event Service must not query Booking Service for every search request.

The Event Service therefore maintains a local projection of distinct configured prices:

### EventPriceTier

Suggested fields:

- `id`
- `event_id`
- `price`
- `currency`

Suggested uniqueness:

- unique `(event_id, price, currency)`

Example:

An event has configured prices:

- 40 EUR
- 70 EUR
- 120 EUR

A search for 60–80 EUR matches because 70 EUR is an actual configured price.

Minimum and maximum price alone are not sufficient because an event with only 40 EUR and 120 EUR seats would incorrectly appear to overlap 60–80 EUR.

The Booking Service remains authoritative for individual seat prices.

The Event Service price-tier projection is eventually consistent and is used for event filtering only.

Current seat availability does not affect price filtering in the initial version. The filter is based on configured prices, not currently available prices.

---

## 10. Event Search

Event filters:

- category
- location
- date range
- price range

Search should support:

- pagination
- stable sorting
- optional filters
- inclusive price bounds
- explicit date semantics
- normalized cache keys

Useful indexes may include:

- `(status, start_time_utc)`
- `(category_id, start_time_utc)`
- `(location, start_time_utc)`
- `start_time_utc`
- EventPriceTier indexes on `(price, event_id)` and `(event_id, price)`

Only published and relevant future events should appear in normal customer search unless another behavior is explicitly requested.

---

## 11. Redis Rules

Redis is used by the Event Service for:

- filtered event-search results
- hot event details

Redis is not authoritative.

PostgreSQL remains the source of truth.

### Suitable cache keys

Event detail:

```text
event:details:v1:{eventId}
```

Search:

```text
event:search:v1:{generation}:{hashOfNormalizedQuery}
```

The normalized search input should include:

- category
- normalized location
- dateFrom
- dateTo
- minPrice
- maxPrice
- page
- size
- sort

### Invalidation

When an event is created, updated, published, cancelled, or archived:

- evict its exact event-detail cache key
- increment a search-cache generation value

Example generation key:

```text
event:search:generation
```

Old search keys become unreachable and expire through TTL.

Use TTLs even with explicit invalidation.

Use TTL jitter where helpful to reduce cache stampedes.

### Booking-related caching

Do not use Redis as the source of truth for:

- seat status
- holds
- booking confirmation
- payment state
- cancellation eligibility
- idempotency records

A cached seat map may be added later with a very short TTL, but `POST /seat-holds` must always validate against PostgreSQL.

---

## 12. Booking Service

### Responsibilities

- create seat inventory through an API
- expose seat maps and seat availability
- atomically hold selected seats
- expire holds
- start payment-processing state
- confirm paid holds as bookings
- cancel bookings according to business rules
- release seats after successful refunds
- prevent overselling and double booking
- publish booking lifecycle messages through an outbox

### Authoritative data

- Seat
- SeatHold
- SeatHoldItem
- Booking
- BookingItem
- booking/hold idempotency data
- Booking outbox records

---

## 13. Assigned Seating

Assigned seating is a strict project requirement.

Seats are created through an administrative API.

An event can have multiple price tiers.

### Seat

Suggested fields:

- `id`
- `event_id`
- `section`
- `row_label`
- `seat_number`
- `seat_label`
- `price`
- `currency`
- `status`
- `active_hold_id`
- `hold_expires_at`
- `version`
- `created_at`
- `updated_at`

Seat states:

- `AVAILABLE`
- `HELD`
- `BOOKED`
- `UNAVAILABLE`

Suggested constraints:

- unique `(event_id, seat_label)`
- `price >= 0`
- currency must be EUR for the initial version

The seat is authoritative for its current availability state.

Seat IDs requested in the same operation should be sorted consistently before locking or claiming them to reduce deadlock risk.

A multi-seat hold must be all-or-nothing.

If a user requests six seats and only five can be claimed, none should be held.

---

## 14. Seat Holds

### SeatHold

Suggested fields:

- `id`
- `user_id`
- `event_id`
- `status`
- `expires_at`
- `payment_deadline_at`
- `created_at`
- `confirmed_at`
- `released_at`
- `version`

Seat hold states:

- `ACTIVE`
- `PAYMENT_PENDING`
- `CONFIRMED`
- `EXPIRED`
- `RELEASED`

### SeatHoldItem

Suggested fields:

- `hold_id`
- `seat_id`
- `seat_label`
- `unit_price`
- `currency`

The hold item records a price snapshot.

Price changes after hold creation must not change the amount already offered to the user.

### Hold rules

- Standard hold duration: 10 minutes
- Maximum seats per hold: 6
- One active hold per user per event
- No hold extension
- A hold must be active when payment starts
- Starting payment changes the hold to `PAYMENT_PENDING`
- Payment-processing window: 5 minutes
- A hold cannot be partially confirmed
- Expiration or release must restore all held seats atomically

The 5-minute payment-processing window is distinct from the original 10-minute selection hold.

---

## 15. Booking

A booking represents a completed purchase.

The pre-payment lifecycle belongs to SeatHold.

### Booking

Suggested fields:

- `id`
- `user_id`
- `event_id`
- `source_hold_id`
- `status`
- `confirmation_code`
- `total_amount`
- `currency`
- `created_at`
- `confirmed_at`
- `cancelled_at`
- `version`

Booking states:

- `CONFIRMED`
- `CANCELLATION_PENDING`
- `CANCELLED`

Suggested constraints:

- unique `source_hold_id`
- unique `confirmation_code`

### BookingItem

Suggested fields:

- `id`
- `booking_id`
- `seat_id`
- `seat_label`
- `unit_price`
- `currency`
- `created_at`

BookingItem stores historical snapshots so that later seat metadata or price changes do not modify existing bookings.

### Booking rules

- Multiple bookings for the same event are allowed.
- Maximum six seats per booking.
- Full cancellation only.
- No partial cancellation.
- No seat exchanges.
- A booking is created only after payment success is accepted.
- Booking confirmation must be idempotent.
- A seat must not belong to more than one active purchase.

---

## 16. Idempotency

Idempotency is required because clients, gateways, services, Stripe, and Kafka may retry operations.

### Hold creation

`POST /seat-holds` should accept an idempotency key.

The service should distinguish:

- same key and same request: return original result
- same key and different request: reject as conflict
- concurrent same-key requests: only one operation succeeds

### Payment creation

Payment creation should also accept an idempotency key.

Stripe API requests must use stable idempotency keys for the same logical operation.

Example:

```text
payment-intent:{internalPaymentId}
```

Do not generate a new Stripe idempotency key for every retry of the same logical request.

### Booking confirmation

`PaymentSucceeded` may be delivered more than once.

Booking Service must ensure one payment/hold creates at most one booking.

### Kafka consumers

Every consumer must tolerate at-least-once delivery.

A common pattern is a processed-message table with a uniqueness constraint:

- `consumer_name`
- `event_id`
- `processed_at`

---

## 17. Payment Service

### Responsibilities

- validate payment creation against an active hold
- create Stripe PaymentIntents
- store internal payment state
- process Stripe webhooks
- verify webhook signatures
- handle webhook retries and duplicates
- publish payment lifecycle events
- initiate refunds
- reconcile unresolved payments
- maintain audit history

### Authoritative data

- Payment
- PaymentAttempt
- StripeWebhookEvent
- Payment outbox records

### Payment method and currency

- EUR only
- Card payments only
- Stripe PaymentIntents

### Payment success authority

Only a verified Stripe webhook is authoritative.

Client-side success is not sufficient to create a booking.

### Payment

Suggested fields:

- `id`
- `hold_id`
- `user_id`
- `amount`
- `currency`
- `status`
- `stripe_payment_intent_id`
- `created_at`
- `updated_at`
- `completed_at`
- `failed_at`
- `refunded_at`
- `version`

Suggested payment states:

- `CREATED`
- `REQUIRES_PAYMENT_METHOD`
- `REQUIRES_ACTION`
- `PROCESSING`
- `SUCCEEDED`
- `FAILED`
- `CANCELLED`
- `REFUND_PENDING`
- `REFUNDED`
- `REFUND_FAILED`

Do not mirror Stripe statuses blindly. Maintain an internal state model and map Stripe states deliberately.

### PaymentAttempt

Suggested fields:

- `id`
- `payment_id`
- `attempt_number`
- `stripe_payment_intent_id`
- `status`
- `failure_code`
- `failure_message`
- `created_at`
- `completed_at`

Stripe generally encourages reusing the same PaymentIntent for the same purchase. PaymentAttempt can still be used for internal audit history.

### StripeWebhookEvent

Suggested fields:

- `stripe_event_id`
- `event_type`
- `payment_intent_id`
- `payload`
- `processing_status`
- `received_at`
- `processed_at`
- `error_message`
- `attempt_count`

`stripe_event_id` should be unique and used for webhook idempotency.

Webhook processing must:

1. read the raw request payload
2. verify the Stripe signature
3. reject invalid signatures
4. persist the Stripe event idempotently
5. update internal payment state
6. write an outbox message in the same database transaction
7. return promptly

---

## 18. Payment Flow

### Step 1: Create seat hold

Client calls Booking Service.

Example endpoint:

```text
POST /seat-holds
```

Input conceptually includes:

- event
- selected seats
- idempotency key

The user ID comes from JWT, not from an arbitrary request-body field.

Booking Service:

1. validates the event reference and booking eligibility
2. validates seat count
3. validates one-active-hold rule
4. sorts seat IDs
5. atomically claims all seats
6. creates SeatHold
7. creates SeatHoldItems
8. commits
9. returns hold details and expiry

### Step 2: Start payment

Client calls Payment Service.

Example:

```text
POST /payments
```

Payment Service obtains authoritative hold details from Booking Service through a narrow internal API for the first version.

Example internal endpoint:

```text
GET /internal/seat-holds/{holdId}/payment-details
```

Returned data may include:

- hold ID
- authenticated user ID
- amount
- currency
- expiry
- status

Payment Service must never trust an amount supplied by the client.

Payment Service:

1. validates the hold
2. creates an internal Payment
3. creates a Stripe PaymentIntent
4. persists Stripe identifiers
5. returns the client secret

### Step 3: Client completes Stripe interaction

The frontend uses Stripe client-side tooling.

The Stripe secret key must never be exposed to the client.

### Step 4: Stripe webhook

Payment Service verifies and processes the webhook.

On success, Payment Service publishes `PaymentSucceeded` through its outbox.

### Step 5: Confirm booking

Booking Service consumes `PaymentSucceeded`.

In one transaction, it:

1. checks consumer idempotency
2. loads the hold
3. verifies amount and currency
4. verifies hold ownership
5. verifies all seats are still held
6. creates Booking
7. creates BookingItems
8. changes seats from `HELD` to `BOOKED`
9. changes hold to `CONFIRMED`
10. writes `BookingConfirmed` to the outbox
11. commits

Notification Service later consumes `BookingConfirmed`.

---

## 19. Payment Success After Hold Failure

Stripe and Booking Service cannot participate in one atomic transaction.

Therefore, the project must use a saga with compensation.

If payment succeeds but Booking Service cannot create the booking:

1. Booking Service publishes `BookingConfirmationFailed`.
2. Payment Service consumes it.
3. Payment Service initiates a full Stripe refund.
4. Payment Service publishes refund lifecycle events.
5. Notification Service informs the user.

Automatic full refund is required in this scenario.

---

## 20. Cancellation and Refund Rules

Cancellation is allowed until 24 hours before the event starts.

Rules:

- full cancellation only
- full refund
- no partial refund
- no seat exchange
- seats are released only after refund success

Suggested flow:

1. Customer requests cancellation.
2. Booking Service checks ownership and deadline.
3. Booking changes from `CONFIRMED` to `CANCELLATION_PENDING`.
4. Booking Service publishes `BookingCancellationRequested`.
5. Payment Service initiates Stripe refund.
6. Stripe webhook confirms refund.
7. Payment Service publishes `RefundSucceeded`.
8. Booking Service changes Booking to `CANCELLED`.
9. Booking Service releases all seats to `AVAILABLE`.
10. Booking Service publishes `BookingCancelled`.
11. Notification Service sends email notifications.

If refund fails:

- do not release seats
- keep the cancellation unresolved
- retry or reconcile
- expose metrics and operational visibility

---

## 21. Preference Service

### Responsibilities

- store category preferences
- allow users to manage their own preferences
- publish preference lifecycle events
- support asynchronous preference projection

### Authoritative data

- UserPreference
- Preference outbox records

### UserPreference

Suggested fields:

- `id`
- `user_id`
- `category_id`
- `created_at`
- `updated_at`

Suggested uniqueness:

- unique `(user_id, category_id)`

Preferences are category-only in the initial version.

A user may follow multiple categories.

`category_id` is a logical external reference, not a database foreign key to Event Service.

---

## 22. Notification Service

### Responsibilities

- consume Kafka events
- create logical notifications
- maintain a local preference projection if needed
- match published events to category preferences
- send email notifications
- retry failed deliveries
- expose notification history if retained
- prevent duplicate notifications

### Authoritative data

- Notification
- NotificationDeliveryAttempt
- processed-message records
- optional local preference projection

### Notification types

- `BOOKING_CONFIRMED`
- `BOOKING_CANCELLED`
- `NEW_MATCHING_EVENT`
- `EVENT_CANCELLED`
- `PAYMENT_REFUNDED`

### Notification channel

- Email only for the initial version

Use Spring Mail with Mailpit for local development.

### Notification

Suggested fields:

- `id`
- `user_id`
- `type`
- `source_event_id`
- `event_id`
- `booking_id`
- `subject`
- `message`
- `status`
- `created_at`
- `sent_at`

Suggested states:

- `PENDING`
- `SENT`
- `FAILED`

A useful deduplication constraint is conceptually:

- unique `(user_id, source_event_id, type)`

### NotificationDeliveryAttempt

Suggested fields:

- `id`
- `notification_id`
- `attempt_number`
- `channel`
- `status`
- `provider_reference`
- `error_message`
- `attempted_at`

Notification failure must never roll back a booking or payment.

---

## 23. Preference Matching Design

Avoid calling Preference Service synchronously for every new event.

Recommended design:

1. Preference Service publishes `UserPreferencesUpdated`.
2. Notification Service consumes it.
3. Notification Service maintains a local preference projection.
4. Event Service publishes `EventPublished`.
5. Notification Service queries its own projection.
6. Notification Service creates matching email notifications.

This creates eventual consistency, which is acceptable for notifications.

---

## 24. Identity Service and JWT

JWT authentication is included for learning purposes.

### Responsibilities

- user registration
- login
- password hashing
- JWT issuance
- JWT validation strategy
- role assignment
- token claims
- user identity ownership

### Roles

- `ADMIN`
- `CUSTOMER`

### Security rules

- Other services derive `user_id` from the JWT subject.
- Customer-facing APIs must not trust arbitrary user IDs in request bodies.
- Users may access only their own bookings, preferences, and notifications.
- Administrative endpoints require `ADMIN`.
- Customer booking operations require `CUSTOMER`.
- Passwords must be stored using a strong adaptive password hash.
- JWT signing secrets or private keys must not be committed to source control.
- Authentication and authorization should be tested independently from business logic.

Typical permissions:

| Operation | ADMIN | CUSTOMER |
|---|---:|---:|
| Create/update/cancel/archive events | Yes | No |
| Create seats and prices | Yes | No |
| Browse events | Yes | Yes |
| View seat maps | Yes | Yes |
| Hold seats | No | Yes |
| Pay for holds | No | Yes |
| View own bookings | No | Yes |
| Cancel own bookings | No | Yes |
| Manage own preferences | No | Yes |
| Read own notifications | No | Yes |

---

## 25. Kafka Design

Kafka is used for asynchronous communication and decoupling.

### Recommended domain topics

- `event.lifecycle.v1`
- `booking.lifecycle.v1`
- `payment.lifecycle.v1`
- `preference.lifecycle.v1`
- optionally `notification.delivery.v1`

Domain-oriented topics are preferred over creating one topic for every event type.

### Example events

Event context:

- `EventPublished`
- `EventUpdated`
- `EventCancelled`
- `EventArchived`

Booking context:

- `SeatHoldCreated`
- `SeatHoldExpired`
- `BookingConfirmed`
- `BookingCancellationRequested`
- `BookingCancelled`
- `BookingConfirmationFailed`
- `EventPriceTiersChanged`

Payment context:

- `PaymentCreated`
- `PaymentProcessing`
- `PaymentSucceeded`
- `PaymentFailed`
- `PaymentCancelled`
- `RefundRequested`
- `RefundSucceeded`
- `RefundFailed`

Preference context:

- `UserPreferencesUpdated`

### Message keys

Use aggregate identifiers:

- event messages: `eventId`
- booking messages: `bookingId` or `holdId`
- payment messages: `paymentId`
- preference messages: `userId`

Kafka ordering exists within a partition, not globally.

### Event envelope

Every integration event should include:

- `eventId`
- `eventType`
- `eventVersion`
- `occurredAt`
- `producer`
- `correlationId`
- `causationId`
- `aggregateId`
- `payloadSchemaVersion`
- `payload`

Do not serialize JPA entities directly as Kafka contracts.

Integration contracts should be explicit and versioned.

---

## 26. Outbox Pattern

Every service that changes authoritative state and publishes Kafka messages should use a transactional outbox.

The domain change and outbox row must be written in the same PostgreSQL transaction.

Typical outbox fields:

- `id`
- `aggregate_id`
- `event_type`
- `payload`
- `created_at`
- `published_at`
- `attempt_count`
- `last_error`

An independent publisher sends pending events to Kafka.

The outbox provides at-least-once delivery, not exactly-once business processing.

Consumers must remain idempotent.

For the first version, polling the outbox is sufficient.

Change-data capture may be explored later.

Operational metrics should include:

- unpublished outbox count
- oldest unpublished outbox age
- publish failure count
- retry count

---

## 27. REST Versus Messaging

Use REST when:

- the caller needs an immediate result
- the operation is a client-facing command
- the operation is a query
- payment creation needs current hold validation
- authentication is being performed

Use Kafka when:

- announcing completed business facts
- triggering notifications
- propagating projections
- starting compensating actions
- decoupling secondary work
- immediate response is not required

Avoid long chains of synchronous service calls inside the booking flow.

REST generally represents a request.

Kafka events generally represent facts that already happened.

---

## 28. Suggested APIs

Exact request and response contracts still need separate design.

### Identity Service

```text
POST /auth/register
POST /auth/login
POST /auth/refresh
```

A refresh-token flow is optional and should be treated as a separate explicit decision.

### Event Service

```text
POST /events
PUT /events/{eventId}
GET /events
GET /events/{eventId}

POST /events/{eventId}/publish
POST /events/{eventId}/cancel
POST /events/{eventId}/archive
```

Command-oriented lifecycle endpoints are preferred over overloading generic update and delete behavior.

### Booking Service

```text
POST /admin/events/{eventId}/seats
GET  /events/{eventId}/seats

POST /seat-holds
GET  /seat-holds/{holdId}
POST /seat-holds/{holdId}/release

GET  /bookings/{bookingId}
GET  /bookings
POST /bookings/{bookingId}/cancellation
```

Customer booking queries should derive the user from JWT.

### Payment Service

```text
POST /payments
GET  /payments/{paymentId}
POST /payments/{paymentId}/cancel
POST /stripe/webhooks
```

Refunds should be triggered by approved cancellation workflows rather than arbitrary public refund endpoints.

### Preference Service

```text
GET /preferences
PUT /preferences
```

The authenticated user is implied.

### Notification Service

```text
GET /notifications
PATCH /notifications/{notificationId}/read
```

Notification creation should not be exposed publicly.

---

## 29. Time Handling

- Store all timestamps in UTC.
- Store the venue timezone separately.
- Exchange timestamps as ISO 8601.
- Calculate business deadlines using the event's venue timezone when the rule is defined in local event time.
- Convert the resulting deadline to UTC for persistence and comparison.
- Avoid storing local timestamps without timezone context.
- Use a testable clock abstraction for time-dependent behavior.

---

## 30. Concurrency Requirements

The Booking Service must remain correct under concurrent traffic.

Critical scenarios:

- two users request the same seat
- two users request overlapping seat sets
- the same hold request is retried
- a hold expires while payment starts
- payment success arrives more than once
- payment success arrives after hold release
- cancellation is requested twice
- refund success arrives more than once
- event cancellation races with customer cancellation
- seat release races with booking confirmation

The concurrency strategy must be enforced at the database level, not only in application memory.

Possible approaches:

- pessimistic row locking
- optimistic locking with retry
- atomic conditional updates

For assigned multi-seat holds:

- sort seat IDs
- acquire or claim them in a consistent order
- keep transactions short
- verify that all requested seats were claimed
- roll back the full operation if any seat cannot be claimed

The implementation strategy should be selected and justified before coding the booking transaction.

---

## 31. Failure Handling

### Booking succeeds but email fails

- booking remains successful
- Notification Service retries
- failure is exposed in metrics
- delivery may eventually be marked failed

### Kafka is unavailable

- authoritative transactions may still commit with outbox rows
- outbox publisher retries after recovery
- monitor outbox growth

### Redis is unavailable

- Event Service falls back to PostgreSQL
- performance may decrease
- correctness must not change

### Stripe webhook is duplicated

- Payment Service deduplicates by Stripe event ID

### Payment succeeds but booking fails

- automatic full refund

### Refund fails

- do not release seats
- retain unresolved cancellation state
- retry and reconcile

### Event Service is unavailable during an existing hold/payment

- Booking Service should rely on its locally owned seat and hold data
- avoid requiring Event Service for every booking transaction

---

## 32. Non-Functional Requirements

- Booking flow must be concurrency-safe.
- Overselling and double booking are forbidden.
- Event search should be fast.
- Notifications must be asynchronous.
- Services should be independently deployable.
- Services should scale horizontally.
- Logs and metrics must be available.
- Strong consistency is required for seat inventory.
- Eventual consistency is acceptable for notifications and projections.
- Redis failure must not corrupt behavior.
- Kafka retries and duplicates must be expected.
- Stripe retries and delayed webhooks must be expected.

---

## 33. Observability

Introduce observability progressively.

At minimum, services should expose:

- structured logs
- request correlation IDs
- trace or correlation propagation through Kafka headers
- metrics
- health checks
- readiness checks

Important metrics:

Booking Service:

- active holds
- expired holds
- hold conflicts
- booking confirmations
- failed booking confirmations
- cancellation requests
- seat contention
- transaction retry count

Payment Service:

- PaymentIntent creation failures
- webhook verification failures
- webhook processing failures
- payment successes
- payment failures
- refund successes
- refund failures
- unresolved payments

Kafka/outbox:

- consumer lag
- unpublished outbox count
- oldest outbox message age
- dead-letter or terminal failure count
- duplicate event count

Notification Service:

- pending notifications
- successful emails
- failed emails
- retry count
- oldest pending notification

Redis:

- cache hits
- cache misses
- cache latency
- fallback-to-database count

---

## 34. Testing Strategy

Test behavior and invariants, not only line coverage.

### Unit tests

- state transitions
- validation
- cancellation deadline
- price-range matching
- event edit restrictions
- internal status mapping
- permission rules

### Repository/integration tests

Use real PostgreSQL where possible.

Test:

- uniqueness constraints
- optimistic versions
- lock behavior
- atomic seat claiming
- rollback of partial multi-seat holds
- idempotency constraints
- outbox persistence

### Concurrency tests

Run parallel requests against the Booking Service.

Verify:

- one seat cannot be held twice
- overlapping seat requests remain atomic
- inventory state remains valid
- retries do not create duplicates
- deadlocks are handled or minimized

### Kafka tests

Verify:

- events are published from outbox
- duplicate messages are ignored safely
- projections update correctly
- consumer retry behavior
- schema evolution assumptions

### Stripe tests

Use Stripe test mode and test cards.

Verify:

- successful card payment
- failed payment
- authentication-required payment
- duplicated webhooks
- delayed webhook
- invalid signature
- refund success
- refund failure simulation where possible
- payment success followed by booking compensation

### Security tests

Verify:

- unauthorized requests fail
- customers cannot call admin APIs
- users cannot access other users' resources
- JWT expiry and invalid signature behavior
- role claims are enforced

### Time tests

Use a controlled clock.

Verify:

- 10-minute hold expiry
- 5-minute payment-processing deadline
- 24-hour cancellation cutoff
- daylight-saving timezone cases

---

## 35. Recommended Development Sequence

Do not create all services simultaneously.

### Phase 0: Design artifacts

Before implementation, define:

- state machines
- invariants
- service contracts
- event contracts
- error model
- security model
- database ownership

### Phase 1: Event Service foundation

Implement:

- Event
- Category
- lifecycle rules
- filtering
- EventPriceTier projection model
- migrations
- tests
- no Redis initially

### Phase 2: Booking Service foundation

Implement:

- Seat
- SeatHold
- SeatHoldItem
- Booking
- BookingItem
- seat creation API
- atomic multi-seat holds
- expiration
- cancellation state preparation
- concurrency tests

This is the most important technical phase.

### Phase 3: Identity and JWT

Implement:

- registration
- login
- password hashing
- JWT issuance
- role enforcement
- authenticated user propagation

Identity can be moved earlier if authentication is required for all integration testing.

### Phase 4: Kafka and outbox

Implement:

- outbox tables
- polling publishers
- integration event envelopes
- idempotent consumers
- retry behavior
- failure simulations

### Phase 5: Payment Service and Stripe

Implement:

- Payment
- PaymentIntent creation
- Stripe idempotency
- webhook verification
- payment events
- booking confirmation
- compensation refund

### Phase 6: Preference and Notification Services

Implement:

- category preferences
- preference projection
- event matching
- Mailpit email delivery
- retries
- notification persistence

### Phase 7: Redis

Add:

- event-detail caching
- normalized event-search caching
- generation-based invalidation
- TTL and jitter
- cache metrics

Add Redis only after database behavior is correct and measurable.

### Phase 8: Production engineering

Add:

- API Gateway if justified
- centralized observability
- distributed tracing
- container orchestration
- load testing
- chaos/failure testing
- deployment automation

---

## 36. Immediate Next Design Task

Before creating Spring Boot projects and JPA entities, define complete state-transition specifications for:

- Event
- Seat
- SeatHold
- Payment
- Booking

For every transition, specify:

- current state
- target state
- triggering command or integration event
- owning service
- authorization requirement
- preconditions
- transaction boundary
- related entity changes
- emitted outbox event
- duplicate request behavior
- invalid transition behavior
- compensation behavior where relevant

Also define explicit invariants.

Examples:

- A booked seat cannot be held.
- A seat belongs to at most one active hold.
- A hold contains at most six seats.
- A hold cannot be extended.
- A confirmed booking references exactly one confirmed hold.
- A booking total equals the sum of BookingItem snapshots.
- Payment amount and currency must match the hold.
- Booking confirmation happens at most once per payment/hold.
- Seats are released after cancellation only when refund succeeds.
- Only published events are bookable.
- Event price filtering matches an actual configured price tier.
- Customer identity comes from JWT.

---

## 37. Agent Collaboration Rules

Agents implement the work; the owner reviews and signs off. While implementing, agents should:

- identify bugs, race conditions, and hidden coupling
- distinguish required complexity from unnecessary complexity
- propose tests before or alongside implementation
- challenge cross-service foreign keys
- challenge shared database access
- challenge using Redis as authoritative inventory
- challenge synchronous notification logic
- challenge direct client trust for price, user ID, or payment success
- challenge designs that can double-book seats
- challenge event contracts based directly on JPA entities
- challenge distributed transactions across services
- keep the initial version constrained to the finalized requirements
- explicitly label later enhancements as optional
- avoid introducing unrelated patterns merely for sophistication
- compare alternatives using concrete trade-offs
- preserve service ownership and transactional boundaries
- treat retries, duplicates, delays, and partial failure as normal

---

## 38. Finalized Scope

Included:

- microservices
- assigned seating
- administrative seat creation API
- multiple price tiers per event
- event search by category, location, date range, and actual configured price range
- PostgreSQL per service
- JPA/Hibernate
- Kafka
- Redis event caching
- seat holds
- concurrency-safe multi-seat claiming
- 10-minute standard hold
- 5-minute payment-processing window
- maximum six seats
- one active hold per user per event
- Stripe PaymentIntents
- card payments
- EUR
- verified webhooks
- booking after payment success
- automatic compensation refund
- full cancellation
- full refund
- cancellation until 24 hours before start
- JWT authentication
- ADMIN and CUSTOMER roles
- category preferences
- asynchronous email notifications
- outbox pattern
- idempotent consumers
- logs and metrics
- UTC persistence and venue timezone

Excluded initially:

- general admission
- multiple currencies
- partial cancellations
- partial refunds
- seat exchanges
- hold extensions
- promotional codes
- dynamic pricing during a hold
- saved payment methods
- alternative payment providers
- SMS notifications
- multiple notification channels
- marketplace payments
- organizer payouts
- cross-service database joins
- distributed database transactions
- Kubernetes-first development
- Redis as ticket inventory source of truth

---

## 39. Requirement Discipline

Agents must follow the finalized requirements strictly.

They must not silently redefine requirements for convenience.

Examples:

- "Filter events by price range" means matching at least one actual configured price tier inside the inclusive range.
- Assigned seating must not be replaced with general-admission inventory.
- Stripe payment success must come from verified webhooks.
- Seats must not be released before refund success during cancellation.
- Booking notifications must be asynchronous.
- Ticket inventory must remain strongly consistent.

Any proposed deviation should be clearly labelled as an alternative and should not replace the agreed baseline without explicit approval.
