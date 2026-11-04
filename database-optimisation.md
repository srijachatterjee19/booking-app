# Database Optimisation

Baseline inspection of the `booking_test_db` PostgreSQL database (schema at Flyway version 4), recorded on 2 November 2026.

## Step 1. Inspect existing indexes

```sql
SELECT
    tablename,
    indexname,
    indexdef
FROM pg_indexes
WHERE schemaname = 'public'
ORDER BY tablename, indexname;
```

### Result

| tablename             | indexname                   | indexdef                                                                                                    |
| --------------------- | --------------------------- | ----------------------------------------------------------------------------------------------------------- |
| booking               | booking_pkey                | `CREATE UNIQUE INDEX booking_pkey ON public.booking USING btree (id)`                                       |
| flyway_schema_history | flyway_schema_history_pk    | `CREATE UNIQUE INDEX flyway_schema_history_pk ON public.flyway_schema_history USING btree (installed_rank)` |
| flyway_schema_history | flyway_schema_history_s_idx | `CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success)`            |
| properties            | properties_pkey             | `CREATE UNIQUE INDEX properties_pkey ON public.properties USING btree (id)`                                 |
| users                 | uk_users_email              | `CREATE UNIQUE INDEX uk_users_email ON public.users USING btree (email)`                                    |
| users                 | users_pkey                  | `CREATE UNIQUE INDEX users_pkey ON public.users USING btree (id)`                                           |

(6 rows)

### Observations

- Every table has only its primary-key index, plus the unique index on `users.email`.
- The `booking` table has no index on `user_id`, `property_id`, `status`, `check_in_date` or `check_out_date`. PostgreSQL does not create indexes for foreign keys automatically, so lookups by user or property, the search filters and the availability overlap query cannot use an index.

## Step 2. Inspect table sizes

```sql
SELECT
    relname AS table_name,
    pg_size_pretty(pg_total_relation_size(relid)) AS total_size,
    pg_size_pretty(pg_relation_size(relid)) AS table_size
FROM pg_catalog.pg_statio_user_tables
ORDER BY pg_total_relation_size(relid) DESC;
```

### Result

| table_name            | total_size | table_size |
| --------------------- | ---------- | ---------- |
| users                 | 64 kB      | 8192 bytes |
| flyway_schema_history | 48 kB      | 8192 bytes |
| properties            | 48 kB      | 8192 bytes |
| booking               | 48 kB      | 8192 bytes |

(4 rows)

### Observations

- `table_size` is the table data alone; `total_size` also includes its indexes and TOAST storage.
- Each table's data fits in a single 8 kB page, so the test database holds almost no data. At this size PostgreSQL will usually prefer a sequential scan even where an index exists, so query plans here will not reflect production behaviour.

## Step 3. Analyse the availability query

The query plan below is for the availability check behind `existsOverlappingBooking()`: active bookings for property 1 that overlap a stay from 10 to 15 December 2026.

### Query plan

```
Aggregate
  -> Seq Scan on booking
       Filter: (
         status IN ('PENDING', 'CONFIRMED')
         AND check_in_date < '2026-12-15'
         AND check_out_date > '2026-12-10'
         AND property_id = 1
       )
       Rows Removed by Filter: 3
```

### How PostgreSQL executed it

1. **Sequential scan:** there is no suitable index, so PostgreSQL read every row in `booking`.
2. **Filter:** each row was tested against all four conditions (property, status, check-in date, check-out date). All 3 rows failed, so none matched.
3. **Aggregate:** PostgreSQL computed `COUNT(*) > 0` over the empty result and returned `false`, meaning the property is available.

### Performance

| Metric                 | Result     |
| ---------------------- | ---------- |
| Scan type              | Sequential |
| Rows scanned           | 3          |
| Rows removed by filter | 3          |
| Matching rows          | 0          |
| Planning time          | 1.054 ms   |
| Execution time         | 0.798 ms   |

### Observations

- The query is fast only because the table is tiny.
- A sequential scan's cost grows with the size of the whole table, not with the number of bookings for one property. With hundreds of thousands or millions of bookings, every availability check would read the entire table, and this check runs on every `createBooking()` call while the property row is locked, so slow scans would also make concurrent requests for that property wait longer.

## Step 4. Choosing an index

### Which date should we index?

The overlap condition has two range comparisons:

```
check_in_date  < :requestedCheckOut
check_out_date > :requestedCheckIn
```

Either date column could go in the index. A B-tree index can only use a range condition efficiently on one column, so it cannot apply both comparisons as index lookups.

### Starting design

For a standard B-tree index, a reasonable starting point is:

```sql
(property_id, status, check_in_date)
```

- `property_id` is an equality match and narrows the search to a single property.
- `status` narrows it further to the active bookings (`PENDING`, `CONFIRMED`).
- `check_in_date` handles the `check_in_date < :requestedCheckOut` range condition.

The `check_out_date > :requestedCheckIn` condition is then checked as a filter on the rows the index returns.

### How selectivity affects the design

**Scenario A: 100,000 historical bookings, 20 active**

- 99,980 bookings are `CANCELLED`.
- Only 20 bookings are `PENDING` or `CONFIRMED`.
- The status condition eliminates 99.98% of the records.

Here filtering by status is highly useful. Because `status` comes straight after `property_id` in the index, PostgreSQL can go directly to the 20 active entries for the property and skip the cancelled history entirely.

**Scenario B: almost every booking is `CONFIRMED`**

- 100,000 bookings are `CONFIRMED`.
- Only 100 bookings are `CANCELLED`.
- The status condition eliminates just 0.1% of the records.

Here filtering by status provides little benefit, because nearly every row matches. The index still narrows by `property_id` and `check_in_date`, but the `status` column does little to reduce the number of index entries PostgreSQL has to read.

The date condition needs care too. `check_in_date < :requestedCheckOut` is a range, not an exact match. PostgreSQL reads every index entry whose check-in date is before the requested check-out, including all past bookings, not just bookings that check in on one particular date.

### Key terms

| Concept            | Meaning                                                                               |
| ------------------ | ------------------------------------------------------------------------------------- |
| Selectivity        | How much a condition reduces the number of matching rows                              |
| Composite index    | An index built on more than one column                                                |
| Equality condition | A condition matching one exact value, e.g. `property_id = 1`                          |
| Range condition    | A condition matching a span of values, e.g. `check_in_date < :date`                   |
| Index scan         | Reads the matching index entries, then fetches the corresponding table rows if needed |

### Summary

- A composite index works best when its leading columns filter out many rows and its column order matches how the query accesses the data.
- For the availability query, `(property_id, status, check_in_date)` is a reasonable first B-tree index to benchmark, but it is not guaranteed to be optimal for every dataset.
- Both date conditions are range comparisons, and a B-tree cannot necessarily optimise both equally well. PostgreSQL range types (such as `daterange`) with GiST indexes are another approach worth exploring for date-overlap queries.

The difference is between simply creating an index and designing one around the query's access patterns and the data's distribution.

## Step 5. Create the index and compare

### Create the index

Added in `V5__add_booking_availability_index.sql`:

```sql
CREATE INDEX idx_booking_property_status_checkin
ON booking (property_id, status, check_in_date);
```

### Re-run the availability query

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT COUNT(*) > 0
FROM booking
WHERE property_id = 1
  AND status IN ('PENDING', 'CONFIRMED')
  AND check_in_date < '2026-12-15'
  AND check_out_date > '2026-12-10';
```

`BUFFERS` adds how many 8 kB pages the query touched and whether each came from PostgreSQL's memory cache (`hit`) or had to be read in (`read`).

### Before vs after the index

| Metric         | Before   | After    |
| -------------- | -------- | -------- |
| Scan type      | Seq Scan | Seq Scan |
| Index used?    | No       | No       |
| Rows removed   | 3        | 3        |
| Buffers        | 1 read   | 1 hit    |
| Execution time | 0.798 ms | 0.034 ms |

### Why didn't PostgreSQL use the index?

Because the `booking` table contains only three rows.

PostgreSQL's query planner estimates the cost of each possible execution strategy and picks the cheapest. For a tiny table:

- A **sequential scan** reads the table directly.
- An **index scan** has to traverse the index first, then possibly fetch the matching table rows as well.
- The overhead of using the index can be greater than simply scanning the whole table.

So PostgreSQL chose a sequential scan. This is expected behaviour, not a problem with the migration.

### Why was the execution time lower?

| Run                      | Execution time | Buffers              |
| ------------------------ | -------------- | -------------------- |
| First (before the index) | 0.798 ms       | 1 shared buffer read |
| Latest (after the index) | 0.034 ms       | 1 shared buffer hit  |

The latest run benefited from the table's page already being in PostgreSQL's shared buffer cache, so it didn't have to be read in again.

> **Important:** we cannot conclude that the index made the query faster, because PostgreSQL did not use it. The difference is largely explained by caching and normal measurement variability.

## Step 6. N+1 query problem

`BookingServiceImpl.toResponse()` accesses:

- `booking.getUser().getName()`
- `booking.getProperty().getName()`

Both relationships are configured as `LAZY` on the `Booking` entity:

```java
@ManyToOne(fetch = FetchType.LAZY, optional = false)
private User user;

@ManyToOne(fetch = FetchType.LAZY, optional = false)
private Property property;
```

This can cause an N+1 query problem when retrieving a page of bookings:

1. **1 query** loads the page of bookings. The user and property are not loaded yet; Hibernate puts placeholder proxies in their place.
2. When `toResponse()` calls `getName()` on a proxy, Hibernate runs **an extra query** to load that user or property.
3. For a page of N bookings, this can add up to N queries for users and N for properties.

Hibernate loads each distinct user or property only once per transaction, so the real number of extra queries depends on how many different users and properties appear on the page.

### Measuring it

Enabled Hibernate SQL logging in `src/test/resources/application-test.properties`:

```properties
logging.level.org.hibernate.SQL=DEBUG
spring.jpa.properties.hibernate.format_sql=true
```

Then ran `shouldListBookings()` in `BookingControllerIntegrationTest`. It creates 3 bookings, each with a different user and property, clears the persistence context, and calls `GET /api/bookings`.

### What the logs show

There are 7 distinct `SELECT` statements:

| Query            | Count | Purpose                              |
| ---------------- | ----- | ------------------------------------ |
| Fetch bookings   | 1     | Retrieves the page of bookings       |
| Fetch users      | 3     | Loads each booking's lazy `User`     |
| Fetch properties | 3     | Loads each booking's lazy `Property` |
| **Total**        | **7** |                                      |

Each statement also appears a second time prefixed with `Hibernate:`. That is just a second log output of the same SQL (from `spring.jpa.show-sql=true` in `application.properties`), not additional database queries.

### Why this happens

The `Booking` entity has two lazy relationships:

- `Booking` → `User`
- `Booking` → `Property`

`toResponse()` accesses both. Hibernate first retrieves the bookings, then runs a separate query each time it needs a user's or property's details.

For three bookings:

```
1 + 3 + 3 = 7 queries
```

For 100 bookings with different users and properties, this could become `1 + 100 + 100 = 201` queries. That is the scalability problem to solve.

## Step 7. Fixing the N+1 problem with `@EntityGraph`

### Spring Data JPA `@EntityGraph`

Instead of changing the global fetch strategy of the entity relationships, used `@EntityGraph` on the repository methods. The entity graph specifies that `User` and `Property` should be fetched together with `Booking` for these particular queries.

Applied the entity graph to both paginated methods in `BookingRepository`:

```java
@Override
@EntityGraph(attributePaths = { "user", "property" })
Page<Booking> findAll(Pageable pageable);

@Override
@EntityGraph(attributePaths = { "user", "property" })
Page<Booking> findAll(Specification<Booking> spec, Pageable pageable);
```

This ensures both the normal listing (`getAllBookings()`) and the specification-based search (`searchBookings()`, used by `GET /api/bookings`) retrieve the associated entities efficiently.

### Why `@EntityGraph`?

- Keeps entity relationships lazy by default.
- Lets specific repository queries fetch the relationships they need.
- Avoids unnecessary individual `SELECT` statements.
- Supports fetching `@ManyToOne` relationships while keeping pagination in the database.
- Keeps the fetching strategy next to the repository query rather than changing entity-wide behaviour.

Both associations are to-one relationships, so fetching them does not cause the collection-fetch pagination problem. Joining a to-many collection would multiply the result rows, forcing Hibernate to paginate in memory. Joining a to-one relationship adds no rows.

### Verifying the fix

Reran the integration test that creates three bookings and calls `GET /api/bookings`.

Hibernate generated a single `SELECT` statement joining all three tables (`booking`, `properties`, `users`). The SQL included:

- `JOIN properties`
- `JOIN users`
- `OFFSET`
- `FETCH FIRST`

This confirms that the associated entities are retrieved as part of the paginated booking query.

### Before vs after

| Metric              | Before | After |
| ------------------- | ------ | ----- |
| Booking `SELECT`s   | 1      | 1     |
| User `SELECT`s      | 3      | 0     |
| Property `SELECT`s  | 3      | 0     |
| **Total `SELECT`s** | **7**  | **1** |

The integration test also confirmed that the endpoint still returned the expected three bookings.

### Important observations

**Lazy loading is still enabled**

The fix does not require changing the relationships to `FetchType.EAGER`. This matters because globally eager relationships cause unnecessary data retrieval in endpoints that do not need the associated entities.

**Pagination is preserved**

The generated SQL still contains `OFFSET` and `FETCH FIRST`, so the database continues to apply pagination rather than retrieving every booking and paginating in application memory.

**Pagination count queries**

Spring Data may run a separate count query when it needs to calculate pagination metadata, such as the total number of pages. This is expected and is not an N+1 problem. It was not needed in this test because all three bookings fit on the first page.

**Page serialization warning**

During testing, Spring Data logged a warning about serializing `PageImpl` instances directly. This is separate from the N+1 issue. A stable pagination response DTO, or Spring Data's `PagedModel`, can be considered as a future improvement.

## Step 8. Pagination and sorting

Goal: make sure clients cannot accidentally request huge datasets or trigger inefficient database queries.

Inspected how `GET /api/bookings` handles `Pageable`, then ran the app and sent requests to confirm the behaviour.

### Page size limits

Configured in `src/main/resources/application.properties`:

```properties
spring.data.web.pageable.default-page-size=10
spring.data.web.pageable.max-page-size=50
```

| Request             | Result                      |
| ------------------- | --------------------------- |
| No `page` or `size` | Page 0, size 10, unsorted   |
| `?size=100000`      | HTTP 200, size capped at 50 |
| `?size=0`           | Falls back to size 10       |
| `?page=-1`          | Falls back to page 0        |

The controller takes a plain `Pageable`, with no `@PageableDefault` or `@SortDefault`. An oversized `size` is capped silently rather than rejected.

### Sorting: can clients sort by any entity field?

**Yes, sorting is not restricted.** Nothing validates the `sort` parameter, so clients can sort by any `Booking` field, including nested fields:

| Request                  | Result                                     |
| ------------------------ | ------------------------------------------ |
| `?sort=checkInDate,desc` | HTTP 200, sorted                           |
| `?sort=user.email,asc`   | HTTP 200, sorted through a join on `users` |

This means:

- Clients can sort on columns that have no index, forcing PostgreSQL to sort every matching row before it can return a page.
- Clients can sort by data they should not need to see, such as another user's email.

### Invalid sorting: what happens with `sort=nonExistentField,desc`?

**HTTP 500 Internal Server Error.**

```
org.springframework.data.core.PropertyReferenceException:
No property 'nonExistentField' found for type 'Booking'
```

`GlobalExceptionHandler` does not handle `PropertyReferenceException`, so a client mistake is reported as a server error. It should be a 400 Bad Request with a clear message.

### Pagination: is it offset-based?

**Yes.** `Pageable` is passed through to `findAll(spec, pageable)`, and Hibernate generates:

```sql
offset ? rows fetch first ? rows only
```

Offset pagination is simple and supports jumping to any page, but deep pages get slower: to return page 1,000, PostgreSQL still has to read and discard every row before the offset. The alternative for very large datasets is cursor-based (keyset) pagination, which continues from the last row seen instead of counting past an offset.

### Summary

| Question           | Finding                    | Status                    |
| ------------------ | -------------------------- | ------------------------- |
| Maximum page size  | Capped at 50               | OK                        |
| Default page size  | Page 0, size 10            | OK                        |
| Sorting            | Any entity or nested field | Needs improvement         |
| Invalid sort field | HTTP 500                   | Needs fixing              |
| Pagination         | Offset-based               | Scalability consideration |

### Requirements

1. Only allow sorting by explicitly approved fields.
2. Support ascending and descending directions.
3. Reject unknown fields with HTTP 400 Bad Request.
4. Prevent clients from sorting by arbitrary nested relationships such as `user.email`.
5. Preserve existing pagination and filtering functionality.

### Allowed sort fields

For now, sorting is limited to these fields:

| Field              | Allowed |
| ------------------ | ------- |
| `id`               | Yes     |
| `checkInDate`      | Yes     |
| `checkOutDate`     | Yes     |
| `numberOfNights`   | Yes     |
| `status`           | Yes     |
| `user.email`       | No      |
| `property.name`    | No      |
| `nonExistentField` | No      |

### Design choices

**1. Where does Spring expose the requested sort information?**

On the `Pageable` the controller already receives. Spring's argument resolver turns `?sort=checkInDate,desc&sort=status` into a `Sort` object:

```java
for (Sort.Order order : pageable.getSort()) {
    order.getProperty();   // "checkInDate"
    order.getDirection();  // DESC
}
```

Each `sort` parameter becomes one `Sort.Order`, so a request can carry several orders, and all of them need checking.

Validation must happen before the repository call. Currently the invalid field only fails inside `findAll(spec, pageable)`, when Spring Data builds the query, which is where the `PropertyReferenceException` and the 500 come from.

**2. Should validation happen in the controller or a reusable component?**

The logic goes in a reusable component, such as a small `SortValidator` class, called from the controller. This means:

- The allowlist lives in one place and can be unit tested.
- `getAllBookings` and any future paged endpoint use the same rules.
- The controller stays thin: it calls the validator, then passes the `Pageable` to the service.

Checking request parameters belongs at the web boundary, so it is called from the controller rather than the service. The service always receives a sort it can trust.

**3. How will invalid sort fields be handled consistently?**

- Every `Sort.Order` is checked against the allowlist (`id`, `checkInDate`, `checkOutDate`, `numberOfNights`, `status`) using exact matches.
- Nested paths are rejected automatically, because `"user.email"` is not in the set. This covers requirement 4 with no separate rule.
- Directions need no extra check, because Spring has already parsed `asc` and `desc` (requirement 2).
- On the first unknown field, a custom `InvalidSortFieldException` is thrown. Its message names the field and lists the allowed ones, e.g. `Invalid sort field 'user.email'. Allowed fields: id, checkInDate, ...`.

`InvalidSortFieldException` is **not** a domain exception. It represents invalid HTTP/API query input, not a business rule, so it lives in an API, web or validation package rather than alongside domain exceptions such as `InvalidBookingStateException` and `PropertyUnavailableException`.

Malformed directions must also be rejected by the allowlist. With `sort=checkInDate,sideways`, Spring does not reject the request; it interprets `sideways` as a second property name. Because `sideways` is not an approved field, the allowlist rejects it.

**4. How will the validation failure be mapped to HTTP 400?**

A handler is added to the existing `GlobalExceptionHandler`, in the same style as the others:

```java
@ExceptionHandler(InvalidSortFieldException.class)
public ResponseEntity<Map<String, String>> handleInvalidSortField(InvalidSortFieldException ex) {
    return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
}
```

Clients get the same `{"error": "..."}` response shape as the existing validation errors.

**`PropertyReferenceException` is a defensive fallback only.** The validator is the primary mechanism and catches invalid sorting before the repository call. Mapping `PropertyReferenceException` to 400 as well is a safety net, so a sort that slips past the validator in future still does not produce a 500, but it is not relied on for validation.

**Test cases**

| Request                         | Expected |
| ------------------------------- | -------- |
| `?sort=id,asc`                  | HTTP 200 |
| `?sort=checkInDate,desc`        | HTTP 200 |
| `?sort=id,asc&sort=status,desc` | HTTP 200 |
| `?sort=user.email,asc`          | HTTP 400 |
| `?sort=property.name,asc`       | HTTP 400 |
| `?sort=nonExistentField,desc`   | HTTP 400 |
| `?sort=checkInDate,sideways`    | HTTP 400 |

## Step 9. Deep offset pagination

```
GET /api/bookings?page=10000&size=50
```

`page=10000&size=50` returns HTTP 200 with an empty page, because there are only 3 bookings. To get there, PostgreSQL still has to produce and throw away every row before row 500,000.

Ran the request against a separate copy of the app on port 8081, captured the SQL Hibernate generated, and ran that SQL through `EXPLAIN ANALYZE` on `booking_db`.

### Response

```
HTTP 200
{"content":[], "number":10000, "size":50, "pageable":{"offset":500000},
 "totalElements":3, "totalPages":1, "empty":true, "last":true}
```

### Generated SQL

Hibernate ran two queries:

```sql
select b.*, p.*, u.* from booking b
join properties p on p.id = b.property_id
join users u on u.id = b.user_id
offset ? rows fetch first ? rows only      -- bound: 500000, 50

select count(b.id) from booking b
```

### Query plan (abridged)

```
Limit  (actual rows=0)
  -> Hash Join  (actual rows=3)
       Hash Cond: (u1_0.id = b1_0.user_id)
       -> Seq Scan on users
       -> Hash
            -> Hash Join  (actual rows=3)
                 Hash Cond: (p1_0.id = b1_0.property_id)
                 -> Seq Scan on properties
                 -> Hash
                      -> Seq Scan on booking  (actual rows=3)
Execution Time: 0.141 ms
```

### How PostgreSQL handles the request

1. **Spring works out the offset:** `page × size = 10000 × 50 = 500,000`, and passes it as `OFFSET 500000 FETCH FIRST 50`.
2. **PostgreSQL can't jump to row 500,000.** `OFFSET` counts rows by position, so the database has to produce rows in order and throw away the first 500,000 before it returns anything. The plan shows this:
   - The joins (`Hash Join`) run on every booking first.
   - Then the `Limit` node at the top discards rows up to the offset.
   - Here only 3 rows exist, so all 3 were joined and then discarded (`actual rows=0` at `Limit`).
3. **Spring runs a count query.** The page came back empty, so Spring couldn't tell the total from the results and ran `select count(...)` to fill in `totalElements` and `totalPages`.

The query took 0.141 ms only because the table has 3 rows.

### Why deep pagination becomes expensive

- **The cost grows with the offset, not the page size.** Page 10,000 reads 500,050 rows to return 50, so every page is slower than the one before it.
- **The work is done on rows that are thrown away.** The plan shows the joins to `properties` and `users` running before the `Limit`. With real data, that means 500,000 bookings joined to their user and property and then discarded.
- **Sorting makes it worse.**
  - With `sort=checkInDate` and no suitable index, PostgreSQL has to sort the matching rows and keep the top 500,050 before it can skip any.
  - An index on the sort column avoids the sort, but PostgreSQL still walks 500,050 index entries and fetches those table rows.
- **The count query adds a full scan.** Spring often runs `count(*)` as well, which reads every matching row on each request.
- **Pages aren't stable.** If bookings are added or deleted between requests, rows shift between pages, so a client paging through can see duplicates or miss rows.

### Missing `ORDER BY`

The query has no `ORDER BY` when the client doesn't pass a `sort`. Without one, PostgreSQL doesn't guarantee row order, so the same page number can return different rows on different requests. Offset pagination needs a deterministic sort, at minimum a fallback to `id`.

### Offset vs keyset pagination

| Characteristic     | Offset                 | Keyset                        |
| ------------------ | ---------------------- | ----------------------------- |
| Navigation         | Page numbers           | Next/previous cursor          |
| Deep pages         | Increasingly expensive | Efficient with suitable index |
| Random page access | Supported              | Not naturally supported       |
| Concurrent inserts | Can cause page drift   | More stable                   |
| Implementation     | Simple                 | More complex                  |
| Total count        | Often calculated       | Can be omitted                |

### Requirements: deterministic default sort

1. If a client provides no `sort` parameter, default to `id ASC`.
2. If a client explicitly provides a sort, preserve it.
3. If a client provides multiple sort fields, preserve their requested order.
4. Keep the existing sort allowlist validation.
5. Verify the generated SQL includes `ORDER BY` when no sort is supplied.

### Implementation: default sort

Added `@SortDefault` to the `Pageable` parameter of `getAllBookings()` in `BookingController`:

```java
@GetMapping
public Page<BookingResponse> getAllBookings(
        @RequestParam(required = false) BookingStatus status,
        @RequestParam(required = false) Long userId,
        @RequestParam(required = false) Long propertyId,
        @SortDefault(sort = "id", direction = Sort.Direction.ASC) Pageable pageable) {

    sortValidator.validate(pageable, ALLOWED_SORT_FIELDS);
    ...
}
```

- Spring applies `@SortDefault` only when the request has no `sort` parameter. An explicit sort, including several fields, is passed through unchanged and in the requested order.
- `@SortDefault` was chosen over `@PageableDefault` because `@PageableDefault` also sets a default page size, which would override the configured `spring.data.web.pageable.default-page-size`.
- `SortValidator` still runs on every request. The default `id` passes because it is on the allowlist.

### Verifying the generated SQL

Ran the app and checked the SQL Hibernate generated for each case:

| Request                                  | HTTP | Generated SQL                                            |
| ---------------------------------------- | ---- | -------------------------------------------------------- |
| No `sort`                                | 200  | `order by b1_0.id offset ? rows fetch first ? rows only` |
| `?sort=checkInDate,desc`                 | 200  | `order by b1_0.check_in_date desc ...`                   |
| `?sort=status,desc&sort=checkInDate,asc` | 200  | `order by b1_0.status desc, b1_0.check_in_date ...`      |
| `?sort=user.email`                       | 400  | No query executed                                        |

- The query without a `sort` parameter now includes `ORDER BY`. PostgreSQL sorts ascending by default, so `ASC` is not written out.
- An explicit sort does not get `id` added to it.
- Multiple sort fields keep their requested order.
- Invalid fields are still rejected before any query runs.

### Integration tests

Added three tests to `BookingControllerIntegrationTest`:

| Test                                          | Request                                 | Assertion                                                                                                              |
| --------------------------------------------- | --------------------------------------- | ---------------------------------------------------------------------------------------------------------------------- |
| `shouldDefaultToSortingBookingsByIdAscending` | No `sort`                               | Returned booking IDs are ascending                                                                                     |
| `shouldSortBookingsByCheckInDateDescending`   | `sort=checkInDate,desc`                 | Check-in dates are descending: 2026-12-20, 2026-12-10, 2026-12-01                                                      |
| `shouldSupportMultipleSortFields`             | `sort=status,desc&sort=checkInDate,asc` | Status descending (`PENDING`, `PENDING`, `CONFIRMED`, `CONFIRMED`), with check-in date ascending as the secondary sort |

Test design:

- **Isolated data:** each test creates its own property and filters by its `propertyId`, so other bookings in the test database cannot affect the result.
- **Orders that cannot match by accident:** the test data is arranged so the expected order differs from the other possible orders. The default-sort bookings have check-in dates running backwards, the date-sort bookings are inserted out of date order, and the multi-sort expected order differs from both ID order and check-in date order alone. A wrong sort makes the test fail.
- **Values and IDs:** each test asserts the sorted values (`id`, `checkInDate`, `status`) and the exact booking ID in each position.
- **Status ordering:** status is stored as a string (`EnumType.STRING`), so descending order puts `PENDING` before `CONFIRMED`.
- **Helpers:** `createUser()`, `createProperty()` and `createBooking(...)` keep each test's setup short.

## Step 10. Optimistic locking for booking status changes

### The race condition

`confirmBooking()` and `cancelBooking()` both:

1. Load a booking.
2. Check its current status.
3. Change its status.
4. Save it.

Nothing locked the row, and the status check ran in Java, not in the database. Two concurrent requests could therefore both pass their checks:

| Time | Transaction A (confirm)                                 | Transaction B (cancel)                                  |
| ---- | ------------------------------------------------------- | ------------------------------------------------------- |
| 1    | Reads `PENDING`                                         |                                                         |
| 2    |                                                         | Reads `PENDING`                                         |
| 3    | Check passes (`status == PENDING`)                      |                                                         |
| 4    |                                                         | Check passes (`status != CANCELLED`)                    |
| 5    | `UPDATE ... SET status='CONFIRMED' WHERE id=1`, commits |                                                         |
| 6    |                                                         | `UPDATE ... SET status='CANCELLED' WHERE id=1`, commits |

- **Both clients received `200 OK`:** A was told the booking was `CONFIRMED`, B that it was `CANCELLED`.
- **The last write won:** the database ended up `CANCELLED`, so A's success response was wrong.
- **The status rule was bypassed:** the booking moved from confirmed to cancelled without either check seeing the other's change.

The pessimistic lock in `createBooking()` does not help here: it locks the _property_ row while checking for overlapping _new_ bookings. Status changes update an existing booking row and never take that lock.

### Options considered

|                                | Optimistic locking (`@Version`)                                               | Pessimistic locking (`SELECT ... FOR UPDATE`)                            |
| ------------------------------ | ----------------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| How it works                   | `UPDATE ... WHERE id=? AND version=?`; a stale write updates 0 rows and fails | The second transaction waits for the row lock, then reads the new status |
| Cost when there is no conflict | None                                                                          | A row lock on every confirm and cancel                                   |
| Losing request                 | Fails with `OptimisticLockingFailureException`                                | Waits, then fails the existing status check                              |
| Protects                       | Every update to a booking, including future code paths                        | Only methods that use the locking query                                  |
| Schema change                  | `version` column                                                              | None                                                                     |
| Error message                  | Generic ("modified by another request")                                       | Specific ("Only pending bookings can be confirmed")                      |

**Chosen: optimistic locking.** Two requests changing the _same_ booking at the _same_ moment is rare, so a lock on every status change would be paid for constantly to guard against an occasional event. `@Version` costs nothing when there is no conflict, and protects every write to a booking automatically.

### Implementation

**Entity** (`Booking.java`):

```java
@Version
@Column(nullable = false)
@Setter(AccessLevel.NONE)
private Long version;
```

Hibernate manages the value; there is no public setter.

**Migration** (`V6__add_booking_version.sql`):

```sql
ALTER TABLE booking
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
```

Existing bookings start at version 0.

**Service** (`confirmBooking()` and `cancelBooking()`):

```java
booking.setStatus(BookingStatus.CONFIRMED);
Booking saved = bookingRepository.save(booking);
bookingRepository.flush();

log.info("Booking {} confirmed", saved.getId());
```

Hibernate normally runs the `UPDATE` when the transaction commits, after the method returns. Without `flush()`, the success would be logged first and the conflict detected afterwards, so a rejected change would still appear in the logs as a success. Flushing runs the version-checked `UPDATE` before the log line.

**Exception handler** (`GlobalExceptionHandler`):

```java
@ExceptionHandler(OptimisticLockingFailureException.class)
public ResponseEntity<Map<String, String>> handleOptimisticLockingFailure(
                OptimisticLockingFailureException ex) {

        log.warn("Concurrent modification rejected: {}", ex.getMessage());

        return ResponseEntity
                        .status(HttpStatus.CONFLICT)
                        .body(Map.of("error", "The booking was modified by another request. "
                                        + "Reload it and try again."));
}
```

- **409, not 500:** without this handler, the catch-all would have returned `500 Internal Server Error` for a normal concurrency conflict.
- **WARN without a stack trace:** a conflict is expected behaviour under concurrency, not a bug.
- **Generic message:** the exception message names internal entity classes, so it is logged but not returned.

### Generated SQL

Every update to a booking now includes the version check:

```sql
update booking
set check_in_date=?, check_out_date=?, number_of_nights=?, property_id=?,
    status=?, user_id=?, version=?
where id=? and version=?
```

The same race with optimistic locking:

| Time | Transaction A (confirm)                                          | Transaction B (cancel)                                                   |
| ---- | ---------------------------------------------------------------- | ------------------------------------------------------------------------ |
| 1    | Reads `PENDING`, version 0                                       |                                                                          |
| 2    |                                                                  | Reads `PENDING`, version 0                                               |
| 3    |                                                                  | `... WHERE id=1 AND version=0` updates 1 row, version becomes 1, commits |
| 4    | `... WHERE id=1 AND version=0` updates **0 rows**                |                                                                          |
| 5    | `OptimisticLockingFailureException`, rolled back, `409 Conflict` |                                                                          |

Whichever transaction writes second is working from a stale version, matches no rows, and is rejected.

### Migration verified

`V6__add_booking_version.sql` adds the column as `NOT NULL DEFAULT 0`, so PostgreSQL fills every existing row with `0` while adding it. This is what allows a non-null column to be added to a table that already contains data.

Flyway applied it to both databases:

```
Current version of schema "public": 5
Migrating schema "public" to version "6 - add booking version"
Successfully applied 1 migration to schema "public", now at version v6
```

| Check         | `booking_db`                   | `booking_test_db`                      |
| ------------- | ------------------------------ | -------------------------------------- |
| Column        | `version`, `bigint`            | `version`, `bigint`                    |
| Nullable      | `NO`                           | `NO`                                   |
| Default       | `0`                            | `0`                                    |
| Flyway V6     | Applied successfully           | Applied successfully                   |
| Existing rows | 4 bookings, all at version `0` | None (tests clean up after themselves) |

### Which Spring exception represents the failure

Hibernate detects the conflict when the version-checked `UPDATE` matches 0 rows and throws its own `StaleObjectStateException` (or JPA's `jakarta.persistence.OptimisticLockException`). Spring Data repositories translate it into `ObjectOptimisticLockingFailureException` (`org.springframework.orm`).

The handler catches its parent, `org.springframework.dao.OptimisticLockingFailureException`, so it also covers any other Spring data-access technology that reports the same kind of conflict.

**API response:** `409 Conflict`. The request was valid but conflicts with the booking's current state; the client can resolve it by reloading and retrying. A `500` would wrongly signal a server fault.

### Integration tests

`BookingOptimisticLockingIntegrationTest` is not `@Transactional`, so the competing transactions each commit for real.

| Test                                             | What it verifies                                                                                                                                                                                                                                                                           |
| ------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `shouldAllowOnlyOneOfTwoConcurrentStatusChanges` | Two transactions, running the real `confirmBooking()` and `cancelBooking()`, both load the booking (`PENDING`, version 0) before either writes. Exactly one succeeds, the other fails with `OptimisticLockingFailureException`, and the booking ends with the winner's status at version 1 |
| `shouldRejectStatusChangeBasedOnStaleRead`       | The real `confirmBooking()` loads `PENDING` and is paused; the real `cancelBooking()` runs and commits; the confirmation then fails with `OptimisticLockingFailureException`. The booking stays `CANCELLED` at version 1                                                                   |
| `shouldIncrementVersionOnEachStatusChange`       | Confirm takes the version from 0 to 1, then cancel from 1 to 2                                                                                                                                                                                                                             |

#### Testing the real service methods

The concurrency tests call the actual `confirmBooking()` and `cancelBooking()`, so the service's own status checks, `save()` and `flush()` all run unmodified. Hand-written copies of the status changes would only prove that Hibernate's version check works, not that the service methods behave correctly under concurrency.

To guarantee both transactions read the same initial version, a **test-only read gate** pauses each transaction immediately after the service has loaded the booking, before its status check and write:

- `BookingRepository` is replaced with `@MockitoSpyBean`. The service is injected with this wrapper, so production code is unchanged.
- `findById()` is stubbed to run the real query, then wait at a latch, but only on threads the test has marked. The test thread, and Transaction B in the stale-read test, pass straight through.
- The test releases the gate once both transactions have loaded the booking (or, in the stale-read test, once the cancellation has committed).

Which transaction wins varies from run to run, so the test compares the final status with whichever transaction succeeded rather than hardcoding `CONFIRMED` or `CANCELLED`. The outcome is deterministic either way: the first `UPDATE` succeeds and holds the row lock; the second waits for it, then finds version 1, matches 0 rows and fails.

> **Spring Data repositories and `@MockitoSpyBean`:** a Spring Data repository is a JDK dynamic proxy, so `@MockitoSpyBean` wraps it in an interface mock whose default answer forwards calls to the real repository, rather than a true spy (`isSpy()` is `false`). `invocation.callRealMethod()` therefore fails: there is no real method on an interface. The read gate calls the mock's default answer instead, `mockingDetails(bookingRepository).getMockCreationSettings().getDefaultAnswer()`, which runs the real query.

#### Cleanup and thread lifecycle

- **Cleanup survives partial setup.** `@AfterEach` deletes every booking for the test property (not just one tracked booking), then the property, then the user. Each step runs even if an earlier one fails, and only what was actually created is removed.
- **Worker threads always terminate.** The executor is shut down gracefully, forced with `shutdownNow()` if that times out, and the test fails if threads are still running, since they could still hold database row locks.

### Result

**PASS:** `BookingOptimisticLockingIntegrationTest` was run five times in a row:

- `booking_test_db` contained 0 bookings, 0 users and 0 properties before and after the five runs: no test records were left behind.
- The full suite passes: 26 tests on a clean build (`./mvnw clean test`).

### Limitations

- **The 409 response is not tested end to end.** The tests check for `OptimisticLockingFailureException` at the service level; no test sends an HTTP request that ends in the optimistic-locking `409`, because the race cannot be forced through HTTP deterministically.
- **The running Docker image predates this change.** Rebuild with `docker compose up --build` so the `app` container uses optimistic locking.
