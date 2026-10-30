# Booking Availability and Concurrency Control

## 1. Overview

This work focused on implementing date-based booking availability and preventing overlapping reservations for the same property.

The objectives were to:

- Support bookings with explicit check-in and check-out dates.
- Reject overlapping bookings for the same property.
- Treat `PENDING` and `CONFIRMED` bookings as active reservations.
- Allow availability when an existing booking is `CANCELLED`.
- Prevent concurrent requests from creating overlapping bookings.

## 2. Booking Date Model

Updated the `Booking` entity to store:

- `checkInDate`
- `checkOutDate`
- `numberOfNights`

The number of nights is calculated from the check-in and check-out dates rather than being supplied by the client.

The entity exposes a `setStayDates()` method so the dates and calculated duration are updated together.

### Validation rules

- Check-in and check-out dates are mandatory.
- Check-out must be after check-in.
- The resulting stay must be at least one night.
- Database constraints enforce mandatory dates and valid date ordering.

### Date range convention

Booking date ranges use the half-open interval:

```
[checkInDate, checkOutDate)
```

The check-in date is included and the check-out date is excluded. Therefore, a booking ending on 15 December and another beginning on 15 December are adjacent, not overlapping.

## 3. Booking Availability Detection

Added an availability query to `BookingRepository` using JPQL.

Two date ranges overlap when:

- The existing booking's check-in date is before the requested check-out date.
- The existing booking's check-out date is after the requested check-in date.

In logical form:

```
existing.checkInDate < requested.checkOutDate
AND
existing.checkOutDate > requested.checkInDate
```

The query is scoped to the requested property and filters by active booking statuses.

### Active booking statuses

| Status      | Blocks availability? |
|-------------|----------------------|
| `PENDING`   | Yes                  |
| `CONFIRMED` | Yes                  |
| `CANCELLED` | No                   |

When an overlap is found, the service throws `PropertyUnavailableException`, which is handled as **HTTP 409 Conflict**.

## 4. Pessimistic Locking

### The race condition

A simple availability check is not sufficient when multiple requests arrive concurrently.

For example:

1. Request A checks whether a property is available.
2. Request B checks the same property before A has saved its booking.
3. Both requests see no overlapping booking.
4. Both requests attempt to create a booking for the same dates.

This is a race condition: the availability check and booking insertion are not automatically an indivisible operation.

### Solution: pessimistic write lock

Added a property repository method using:

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
```

The method retrieves the property while acquiring a database write lock on its row. The lock is held until the transaction commits or rolls back.

### Booking creation flow

The updated `createBooking()` operation follows this sequence:

1. Retrieve the user.
2. Acquire a pessimistic write lock on the property.
3. Check for overlapping active bookings.
4. If an overlap exists, throw `PropertyUnavailableException`.
5. Otherwise, create a booking with `PENDING` status.
6. Persist the booking.
7. Commit the transaction and release the lock.

The service method is annotated with `@Transactional`, ensuring the lock and availability check execute within the same transaction.

Locking the property row serializes booking creation for that property. Requests for the same property must wait for the lock to be released before checking availability. Requests for different properties can proceed independently.

## 5. Concurrent Integration Testing

Created a dedicated integration test:

`BookingConcurrencyIntegrationTest`

The test uses:

- `@SpringBootTest`
- A real PostgreSQL test database
- The Spring-managed `BookingService`
- `ExecutorService`
- `CountDownLatch`
- `Future` and `ExecutionException`

### Test scenario

Two threads attempt to create overlapping bookings for the same property. A latch coordinates their start.

The test verifies that:

- Exactly one booking succeeds.
- Exactly one request fails with `PropertyUnavailableException`.
- Exactly one booking is persisted.

The test deliberately does not use class-level `@Transactional`. Setup data is committed and visible to both worker threads, and each call to the Spring-managed service runs in its own transaction.

### Result

**PASS** – Concurrent booking integration test

The test passed and verified the expected outcome for the tested concurrent scenario.

> A passing concurrency test is evidence for this scenario, not a formal proof against every possible race condition. The latch coordinates the start of the worker threads, but does not guarantee that both transactions reach the availability query at exactly the same instant.

## 6. Engineering Concepts Practised

- Date-range modelling and half-open intervals
- JPQL overlap detection
- Database constraints
- Transaction boundaries
- Pessimistic locking
- Race conditions and concurrent requests
- Java `ExecutorService`
- `CountDownLatch` synchronisation
- PostgreSQL integration testing
- HTTP 409 Conflict handling

## 7. Outcome

Implemented date-based booking availability and introduced pessimistic locking to protect booking creation from concurrent overlapping requests.

The concurrent integration test passed, providing an end-to-end check of the availability and locking behaviour.
