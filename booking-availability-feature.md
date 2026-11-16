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
