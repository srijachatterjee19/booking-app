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

### Fix

- The tutorial imports `com.example.entities.BookingStatus`. In this project the enum lives in `com.example.enums.BookingStatus`.
