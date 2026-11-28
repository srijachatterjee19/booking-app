# Transactional outbox for the booking service

**Creating a booking** ([BookingServiceImpl.java:52-95](src/main/java/com/example/service/BookingServiceImpl.java#L52-L95)), all in one transaction:

1. It loads the user, then locks the property row (`findByIdForUpdate`). This makes concurrent bookings for the same property run one at a time.
2. It checks for an overlapping booking (status `PENDING` or `CONFIRMED`, with `checkIn < :checkOut AND checkOut > :checkIn`). If one exists, it throws `PropertyUnavailableException` before any event is published.
3. It saves the booking. Because the ID uses `IDENTITY`, the INSERT runs right away and `saved.getId()` exists inside the transaction.
4. It publishes `AvailabilityChangedEvent(propertyId, checkInDate, checkOutDate)`. This only queues the event; nothing touches Redis yet.
5. The transaction commits.

**Cancelling a booking** ([BookingServiceImpl.java:108-134](src/main/java/com/example/service/BookingServiceImpl.java#L108-L134)), also one transaction:

1. It loads the booking and rejects it if it's already `CANCELLED`.
2. It sets the status to `CANCELLED`, saves, and calls `flush()`. The version-checked UPDATE runs at this point, so a concurrent change fails here and the event is never published.
3. It publishes the same event with the property ID and stay dates, then commits.

**Confirming a booking** publishes nothing. That's correct: `PENDING` and `CONFIRMED` both block the dates, so availability doesn't change.

**After the commit** ([AvailabilityCacheInvalidationListener.java:21-34](src/main/java/com/example/booking_api/availability/event/AvailabilityCacheInvalidationListener.java#L21-L34)):

- The listener runs only after a successful commit (`AFTER_COMMIT`), on the same request thread, before the HTTP response is sent. If the transaction rolls back, it never runs.
- It invalidates every month from check-in through the day before check-out. That matches the overlap query, which treats the check-out date as free.
- For each month, `evictMonth` runs one Lua script that increments the month's version key (`availability:property:{id}:{YYYY-MM}:version`) and deletes the cached month (`availability:property:{id}:{YYYY-MM}`).
- When a request reloads the cache ([AvailabilityService.java:108-112](src/main/java/com/example/booking_api/availability/AvailabilityService.java#L108-L112)), it reads the version before querying PostgreSQL. It writes the result only if the version hasn't changed (`CACHE_IF_VERSION_MATCHES`). So a reload that read the database before a commit can't put stale data back into the cache.

**Where it can still go wrong:** the database commit and the Redis invalidation are separate writes. If Redis fails, `evictMonth` catches the error, increments `availability.cache.invalidations{outcome=failure}`, and only logs it. If the process dies between the commit and the listener, nothing is recorded at all. Either way the cache stays stale until it expires, which is 6 hours by default (`PT6H`). That's the same "write to two places" problem the outbox document describes, here applied to Redis instead of Kafka.

## Source context

- Prevent concurrent double bookings.
- Make booking requests idempotent.
- Handle asynchronous payment events.
- Implement a transactional outbox.
- Handle Kafka retries and duplicate events.
- Measure throughput and P95/P99 latency.
- Handle service failures and recovery.

The suggested stack included Java 17, Spring Boot, PostgreSQL, Redis, Kafka and Debezium.

## Why use an outbox

The booking service must update its database and publish an event such as `BookingCreated` or `BookingConfirmed`. A direct database write followed by a Kafka publish creates a dual-write failure window: the database transaction may commit while publishing fails, or the event may publish while the database transaction rolls back.

The outbox pattern puts the booking change and an event record in the **same PostgreSQL transaction**. A separate relay publishes committed outbox rows to Kafka. This prevents a successful booking change from being silently separated from its event record.

## Booking write flow

1. Receive a booking request with an idempotency key.
2. In one database transaction:
   - Validate and reserve the requested inventory using the chosen concurrency control (for example, a constraint or row lock).
   - Create or update the booking.
   - Insert an outbox row describing the domain event.
3. Commit the transaction. The booking and its outbox row are now durable together.
4. A relay reads unpublished outbox rows and publishes them to Kafka.
5. After broker acknowledgement, mark the row as published (or persist relay progress, depending on the relay design).
6. Consumers process events idempotently, since retries or relay restarts can result in duplicate delivery.

```text
Booking API
    |
    | one PostgreSQL transaction
    v
+---------------------+
| booking / inventory |
| outbox event row    |
+---------------------+
    |
    | relay or Debezium CDC
    v
   Kafka
    |
    +--> payment / notification / analytics consumers
```

## Event and outbox data

An outbox record should carry enough information for reliable relay and downstream processing. A practical starting point is:

- `event_id`: stable unique identifier, used for deduplication.
- `aggregate_type`: for example, `Booking`.
- `aggregate_id`: booking identifier and Kafka partition key.
- `event_type`: for example, `BookingCreated`.
- `payload`: versioned event body.
- `occurred_at`: event creation time.
- `published_at` or delivery state: relay tracking when using a polling publisher.

Keep event payloads explicit and versionable. Avoid making consumers infer business meaning from an entire database row.

## Delivery and failure behavior

The outbox gives atomic persistence of the business update and its event intent; it does not by itself guarantee exactly-once delivery to every consumer. Design for **at-least-once delivery**:

- If the process crashes before publishing, the durable outbox row remains and can be retried.
- If Kafka accepts the event but the relay crashes before recording success, the relay may publish it again.
- Consumers should record or otherwise recognize processed `event_id` values so repeated delivery does not repeat side effects.
- Retry transient broker errors with backoff; surface persistent failures and avoid silently dropping rows.
- Preserve per-booking ordering when required by keying Kafka records by `aggregate_id` and ensuring the relay strategy respects that ordering.

## Relay options

**Application polling relay:** The service periodically claims pending rows, publishes them, and records delivery. This is straightforward to understand and operate, but needs safe row claiming, retry handling, cleanup/retention, and monitoring of backlog age.

**CDC relay with Debezium:** Debezium reads committed outbox inserts from PostgreSQL's transaction log and routes them to Kafka. This avoids application polling, but adds connector configuration and operational dependencies. The event schema and routing should follow Debezium's outbox event-router setup.

Choose one relay approach for the first implementation and document its operational trade-offs.

## Booking-specific correctness

The outbox solves reliable event publication, not inventory correctness. Double-booking prevention still belongs in the database transaction and must be enforced through an appropriate concurrency strategy. Idempotency also remains separate: the API should make retries of the same client request safe, while consumers should make duplicate event processing safe.

A useful sequence is:

```text
Request accepted
  -> booking + inventory reservation + outbox event committed atomically
  -> BookingCreated published
  -> payment flow runs asynchronously
  -> payment result arrives as an event
  -> booking state changes with its own outbox event
```

Define the state machine and compensation behavior for payment failure (for example, releasing reserved inventory) before treating a booking as confirmed.

## Operational signals and verification

Track at least:

- Pending outbox row count and oldest-row age.
- Publish successes, failures, and retry counts.
- Kafka consumer lag.
- Duplicate-event handling counts.
- Booking request idempotency conflicts.
- Double-booking prevention under concurrent requests.
- End-to-end event processing latency, alongside API throughput and P95/P99 latency.

For implementation evidence, exercise the failure windows: database rollback, broker unavailable, relay restart after broker acknowledgement, duplicate event delivery, and concurrent attempts to reserve the same inventory. Verify that the booking state and published events remain consistent and that retries do not create duplicate bookings or repeat downstream side effects.

## Implementation so far

### What was built

Booking changes that affect availability now write a durable event in the same PostgreSQL transaction. There is no relay yet, so nothing is sent to Kafka.

| Change | File |
|---|---|
| `outbox_event` table: `event_id` (UUID primary key), `aggregate_type`, `aggregate_id`, `event_type`, `payload` (JSONB), `occurred_at`, `published_at` (null until published). No foreign key to `booking`. | [V7__create_outbox_event.sql](src/main/resources/db/migration/V7__create_outbox_event.sql) |
| Entity. Hibernate generates the UUID; `payload` is mapped as JSON (`@JdbcTypeCode(SqlTypes.JSON)`). | [OutboxEvent.java](src/main/java/com/example/entities/OutboxEvent.java) |
| Repository | [OutboxEventRepository.java](src/main/java/com/example/repository/OutboxEventRepository.java) |
| Versioned payload: `schemaVersion` (1), `bookingId`, `userId`, `propertyId`, `checkInDate`, `checkOutDate`, `status`, `bookingVersion` | [BookingEventPayload.java](src/main/java/com/example/dto/BookingEventPayload.java) |
| `recordBookingCreated` and `recordBookingCancelled`, both `Propagation.MANDATORY`, so they fail if called outside the booking transaction instead of committing the event on their own | [OutboxService.java](src/main/java/com/example/service/OutboxService.java) |
| `createBooking` records `BookingCreated` right after the booking insert. `cancelBooking` records `BookingCancelled` after the version-checked `flush()`, so the payload carries the new version. `confirmBooking` is unchanged. | [BookingServiceImpl.java](src/main/java/com/example/service/BookingServiceImpl.java) |
| Unit test: `OutboxService` mock added for the new constructor argument | [BookingServiceImplTest.java](src/test/java/com/example/service/BookingServiceImplTest.java) |
| Integration tests for the checkpoint (below) | [BookingOutboxIntegrationTest.java](src/test/java/com/example/BookingOutboxIntegrationTest.java) |

The existing Redis invalidation (`AvailabilityChangedEvent` with an `AFTER_COMMIT` listener) is unchanged and still runs alongside the outbox write.

Example rows written by the integration tests:

```text
event_type       | aggregate_id | payload
BookingCreated   | 829          | {"status":"PENDING","userId":545,"bookingId":829,"propertyId":545,"checkInDate":"2026-12-10","checkOutDate":"2026-12-15","schemaVersion":1,"bookingVersion":0}
BookingCancelled | 846          | {"status":"CANCELLED","userId":555,"bookingId":846,"propertyId":555,"checkInDate":"2027-02-01","checkOutDate":"2027-02-04","schemaVersion":1,"bookingVersion":2}
```

Booking 846 has `bookingVersion` 2 because it was confirmed and then cancelled.

### Checkpoint and tests

**Checkpoint:** every committed create or cancel has its matching durable event, and a rolled-back one has none.

| Test | Confirms |
|---|---|
| `createBookingCommitsBookingCreatedEvent` | One `BookingCreated` with the exact payload, version 0 |
| `cancelBookingCommitsBookingCancelledEventWithIncrementedVersion` | One `BookingCancelled`, version 1, matching the booking row |
| `createBookingRollsBackBookingAndEventTogether` | A later step failing during create leaves no booking and no event |
| `cancelBookingRollsBackStatusChangeAndEventTogether` | A later step failing during cancel leaves the booking `PENDING` at version 0, with no cancel event |
| `createBookingRollsBackWhenOutboxWriteFails` | No booking is saved without its event |
| `overlappingBookingIsRejectedWithoutEvent` | A rejected overlapping create writes no event |
| `cancellingAlreadyCancelledBookingWritesNoSecondEvent` | A rejected second cancel writes no event |
| `concurrentOverlappingBookingsWriteOneEventForTheWinner` | Two concurrent overlapping creates produce one event, for the winning booking |
| `cancelLosingOptimisticLockConflictWritesNoEvent` | A cancel that loses an optimistic-lock conflict writes no event |

The tests read `outbox_event` with `JdbcTemplate` and delete the rows they create.

### How to recreate and verify

1. Start PostgreSQL and Redis: `docker compose up -d`. The tests use `booking_test_db` with credentials from `.env`.
2. Run the outbox tests:

   ```bash
   ./mvnw test -Dtest=BookingOutboxIntegrationTest
   ```

   Expected: `Tests run: 9, Failures: 0, Errors: 0`.
3. Run the full suite with `./mvnw test`. Expected: 80 tests, `BUILD SUCCESS`.
4. Check that the rollback tests can fail. In `OutboxService`, temporarily change `Propagation.MANDATORY` to `Propagation.REQUIRES_NEW` and run step 2 again. Expected: exactly two failures:

   ```text
   createBookingRollsBackBookingAndEventTogether   The outbox insert should have rolled back ==> expected: <0> but was: <1>
   cancelBookingRollsBackStatusChangeAndEventTogether   expected: <[BookingCreated]> but was: <[BookingCreated, BookingCancelled]>
   ```

   Change it back to `MANDATORY` afterwards.
5. To look at the rows other tests leave behind:

   ```bash
   docker exec booking-postgres psql -U "$DB_USERNAME" -d booking_test_db \
     -c "SELECT event_type, aggregate_id, payload FROM outbox_event ORDER BY occurred_at DESC LIMIT 5;"
   ```

### Issues hit along the way

**1. The rollback tests passed even when the outbox was broken.**

- **Symptom:** the first version of the rollback tests passed with the outbox write in its own transaction (`REQUIRES_NEW`). They should have failed.
- **Cause:** the simulated failure was thrown inside `OutboxEventRepository.save`, which runs inside the outbox's own transaction. That transaction rolled back along with the booking, so the test couldn't tell one transaction from two.
- **Fix:** the failure now happens after the outbox write has returned. A test-only, synchronous `@EventListener` on `AvailabilityChangedEvent` runs during `publishEvent()`, inside the booking transaction. It calls `entityManager.flush()` to send both rows to PostgreSQL, then throws. With `REQUIRES_NEW` the event row survives and the test fails, as it should (step 4 above).
- **Lesson:** inject failures at a later step of the business transaction, not inside the code under test, and confirm the test fails against a deliberately broken version.

**2. The nested `@TestConfiguration` wasn't loaded.**

- **Symptom:** all 9 tests errored with `No qualifying bean of type 'BookingOutboxIntegrationTest$FailOnceAfterOutboxWrite'`.
- **Cause:** `@SpringBootTest(classes = BookingApiApplication.class)` names the configuration explicitly, which turns off detection of nested `@TestConfiguration` classes.
- **Fix:** add `@Import(BookingOutboxIntegrationTest.FailureInjectionConfig.class)` to the test class.

**3. The unit test stopped compiling.**

- **Cause:** `BookingServiceImpl` gained an `OutboxService` constructor argument.
- **Fix:** add an `@Mock OutboxService` to `BookingServiceImplTest` and pass it to the constructor.

### Not done yet

- **No relay.** `published_at` stays null, and nothing reads the table or publishes to Kafka. Next step: choose a polling relay or Debezium (see [Relay options](#relay-options)).
- **The Redis invalidation can still be missed.** It runs after the commit and is not driven by the outbox, so the gap described at the top of this document remains.
- **The unit test doesn't check the outbox calls.** `BookingServiceImplTest` only mocks `OutboxService`; the integration tests cover the behaviour.
- **Other integration tests don't clean up.** They create bookings through the service and leave their outbox rows in `booking_test_db`.
- **No idempotency key on booking requests yet.**
