docker compose up -d redis
docker compose ps

docker exec -it booking-redis redis-cli
127.0.0.1:6379> PING
PONG
127.0.0.1:6379>

_Verify persistence configuration_
docker exec booking-redis redis-cli CONFIG GET appendonly

1. "appendonly"
2. "yes"

## Availability repository

### Implemented

- Reviewed existing Booking entity and status logic.
  - Active statuses (blocking dates): `PENDING`, `CONFIRMED`. `CANCELLED` does not block.
  - Check-out is exclusive: a stay ending on the 15th does not overlap one starting on the 15th.
- Designed a monthly availability query.
  - Month range is `[monthStart, monthEnd)`, e.g. December 2026 = `2026-12-01` to `2027-01-01`.
  - Overlap condition: `b.checkInDate < :monthEnd AND b.checkOutDate > :monthStart`.
- Introduced `BookingDateRange` projection (`repository/BookingDateRange.java`).
  - Typed `getCheckInDate()` / `getCheckOutDate()` instead of `Object[]` rows.
- Added `findBookingDateRangesForAvailability()` to `BookingRepository`.
  - Filters by property id, active statuses, and overlap with the month.
- Created repository integration tests (`BookingAvailabilityRepositoryIntegrationTest`).
  - Returned: booking entirely inside the month, starting before and ending inside, starting inside and ending after.
  - Excluded: cancelled booking, booking outside the month, booking on another property.
  - Boundaries excluded: check-out on December 1, check-in on January 1.

## Availability cache service

| Method                    | Responsibility                                        |
| ------------------------- | ----------------------------------------------------- |
| `getUnavailableDates()`   | Returns `Optional.empty()` on a cache miss            |
| `cacheUnavailableDates()` | Serializes and stores the monthly calendar with a TTL |
| `evictMonth()`            | Deletes a cached property-month calendar              |

One important distinction:

- Optional.empty() means the calendar hasn't been cached.
- Optional.of(Set.of()) means the calendar was cached and has no unavailable dates.
  That distinction is essential for cache-aside logic.

### Implemented

- Added `AvailabilityCacheKey` (`availability/cache/AvailabilityCacheKey.java`).
  - Key format: `availability:property:{propertyId}:{yyyy-MM}`, e.g. `availability:property:101:2026-12`.
  - Covered by `AvailabilityCacheKeyTest`.
- Added `AvailabilityCacheService` (`availability/cache/AvailabilityCacheService.java`).
  - Stores each property-month as a JSON array of ISO date strings in Redis via `StringRedisTemplate`.
  - Dates are written sorted (`TreeSet`), so cached values are deterministic and readable in `redis-cli`.
  - Reads return an unmodifiable `Set<LocalDate>`.
  - Corrupt cache values raise `IllegalStateException` naming the key.
- Made the TTL configurable in `application.properties`:
  - `app.cache.availability.ttl=PT6H` (six hours). Defaults to `PT6H` if the property is missing.
- Added unit tests (`AvailabilityCacheServiceTest`), with Redis mocked through Mockito.
  - Cache miss returns `Optional.empty()`.
  - Cache hit returns the parsed dates.
  - Dates are cached as sorted JSON with the TTL.
  - An empty calendar is cached as `[]`.
  - `evictMonth()` deletes the key.

### Jackson 3 (Spring Boot 4)

- Spring Boot 4 auto-configures Jackson 3 (package `tools.jackson`), not Jackson 2 (`com.fasterxml.jackson`).
- Injecting `com.fasterxml.jackson.databind.ObjectMapper` failed application startup, which broke every `@SpringBootTest`, including `RedisConnectionTest`.
- Fix: import `ObjectMapper` and `TypeReference` from `tools.jackson`.
- Jackson 3 exceptions are unchecked, so `JsonProcessingException` is gone:
  - Reading catches `RuntimeException`.
  - Writing catches `tools.jackson.core.JacksonException`.
- Tutorial code that imports from `com.fasterxml.jackson` needs the same change.

## Availability service

`AvailabilityService` (`availability/AvailabilityService.java`) answers the question "which dates are unavailable for this property in this month?". It uses the cache-aside pattern: Redis first, PostgreSQL on a miss.

### `getUnavailableDates(propertyId, month)`

1. **Check Redis.** Ask `AvailabilityCacheService` for the cached month.
   - Cache hit: return the cached dates right away. An empty set counts as a hit: the month was cached and has no unavailable dates.
2. **Cache miss: query PostgreSQL.**
   - Month range is `[monthStart, monthEnd)`, e.g. December 2026 = `2026-12-01` to `2027-01-01`.
   - Calls `findBookingDateRangesForAvailability()` with the active statuses `PENDING` and `CONFIRMED`.
3. **Expand booking ranges into single dates.**
   - Each booking is clipped to the month: a check-in before the month starts at `monthStart`, and a check-out after the month ends at `monthEnd`.
   - Every night from check-in up to, but not including, check-out is unavailable. Check-out is exclusive, so the check-out day stays free for the next guest.
   - Dates are collected in a `TreeSet`, so they come out sorted and without duplicates when bookings overlap.
4. **Populate Redis.** Store the result with the configured TTL, so the next request for this month is a cache hit.

The method is `@Transactional(readOnly = true)` because it only reads from the database.

### Example

A booking from `2026-11-28` to `2026-12-03`, requested for December 2026:

- Clipped start: `2026-12-01`, because the check-in is before the month.
- Unavailable: `2026-12-01`, `2026-12-02`.
- `2026-12-03` (check-out) is available.

### Why `checkOut.minusDays(1)`?

A stay from December 28 to January 1 occupies December 28, 29, 30 and 31. January 1 is the checkout date, not an occupied night. We therefore don't need to fetch January's calendar for that request.

### Expected API response

For a request such as:

```
GET http://localhost:8080/api/properties/101/availability?checkIn=2026-12-28&checkOut=2027-01-05
```

The response will look like:

```json
{
  "propertyId": 101,
  "checkInDate": "2026-12-28",
  "checkOutDate": "2027-01-05",
  "available": false,
  "unavailableDates": [
    "2026-12-30",
    "2026-12-31",
    "2027-01-01"
  ]
}
```

### Verify Redis caching actually works

A successful API response doesn't yet prove that Redis is serving the second request. Let's verify that.

#### 1. Make the same request twice

```bash
curl "http://localhost:8080/api/properties/1/availability?checkIn=2026-12-28&checkOut=2027-01-05"

curl "http://localhost:8080/api/properties/1/availability?checkIn=2026-12-28&checkOut=2027-01-05"
```

#### 2. Inspect Redis

```bash
docker exec -it booking-redis redis-cli
```

Then:

```
KEYS availability:property:1:*
```

Expected:

```
availability:property:1:2026-12
availability:property:1:2027-01
```

Inspect the values:

```
GET availability:property:1:2026-12
GET availability:property:1:2027-01
```

Check their TTL:

```
TTL availability:property:1:2026-12
```

You should see a positive number of seconds, initially around 21600 for a six-hour TTL.

### Stale cache problem

Currently, your availability endpoint can cache a calendar for six hours. But imagine:

1. A property is available on December 15.
2. Someone checks availability, and Redis caches December's calendar.
3. Another user successfully creates a booking for December 15.
4. The cached calendar still says December 15 is available.

We need to prevent that stale result from persisting.

### Transaction-aware cache invalidation

Our rule:

> Only invalidate Redis after the database transaction successfully commits.

We will use Spring's `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`.

This means:

- Booking transaction commits → invalidate the relevant monthly cache keys.
- Booking transaction rolls back → do not invalidate.
- A booking spans multiple months → invalidate every affected month.

### Why `AFTER_COMMIT`?

Consider a booking transaction that fails because of a database constraint:

- If we invalidate before commit, Redis is unnecessarily cleared.
- If the transaction rolls back, the listener doesn't execute.
- If the transaction commits, the listener deletes the affected calendars.

This ties cache invalidation to successful database changes.

### Verify cache invalidation

#### 1. Clear the stale December key

In a second terminal:

```bash
docker exec booking-redis redis-cli DEL availability:property:1:2026-12
```

#### 2. Cache December again

```bash
curl "http://localhost:8080/api/properties/1/availability?checkIn=2026-12-01&checkOut=2027-01-01"
```

`unavailableDates` should show `2026-12-15` and `2026-12-16`, from booking 9.

#### 3. Check that the key is back

```bash
docker exec booking-redis redis-cli KEYS 'availability:property:1:*'
```

#### 4. Create another December booking

```bash
curl -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{"userId":1,"propertyId":1,"checkInDate":"2026-12-20","checkOutDate":"2026-12-22"}'
```

#### 5. Check the keys again

```bash
docker exec booking-redis redis-cli KEYS 'availability:property:1:*'
```

`availability:property:1:2026-12` should now be gone, which shows the after-commit listener cleared it.

#### 6. Optional: confirm a fresh calendar is fetched

```bash
curl "http://localhost:8080/api/properties/1/availability?checkIn=2026-12-01&checkOut=2027-01-01"
```

### Known limitation

A concurrent cache miss could read old database data and repopulate Redis just after another transaction invalidates the key.

We'll address cache consistency and failure handling in a later reliability stage.

### Availability cache invalidation test

#### Successful transaction

1. Publish availability event
2. Database transaction commits
3. `AFTER_COMMIT` listener executes
4. December and January Redis keys are evicted

#### Rolled-back transaction

1. Publish availability event
2. Transaction rolls back
3. `AFTER_COMMIT` listener does not execute
4. Redis keys remain untouched

### Redis failure handling

Next is Redis failure handling. We want your availability API to remain operational even if Redis becomes unavailable.

The design principle is:

- PostgreSQL is the source of truth.
- Redis is an optimisation, not a dependency for correctness.
- A Redis read failure should trigger a PostgreSQL fallback.
- A Redis write failure should not prevent an otherwise successful availability response.
- Cache invalidation failures must be observable because they can leave stale data behind.
