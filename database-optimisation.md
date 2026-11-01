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

| tablename | indexname | indexdef |
|---|---|---|
| booking | booking_pkey | `CREATE UNIQUE INDEX booking_pkey ON public.booking USING btree (id)` |
| flyway_schema_history | flyway_schema_history_pk | `CREATE UNIQUE INDEX flyway_schema_history_pk ON public.flyway_schema_history USING btree (installed_rank)` |
| flyway_schema_history | flyway_schema_history_s_idx | `CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success)` |
| properties | properties_pkey | `CREATE UNIQUE INDEX properties_pkey ON public.properties USING btree (id)` |
| users | uk_users_email | `CREATE UNIQUE INDEX uk_users_email ON public.users USING btree (email)` |
| users | users_pkey | `CREATE UNIQUE INDEX users_pkey ON public.users USING btree (id)` |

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

| table_name | total_size | table_size |
|---|---|---|
| users | 64 kB | 8192 bytes |
| flyway_schema_history | 48 kB | 8192 bytes |
| properties | 48 kB | 8192 bytes |
| booking | 48 kB | 8192 bytes |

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

| Metric | Result |
|---|---|
| Scan type | Sequential |
| Rows scanned | 3 |
| Rows removed by filter | 3 |
| Matching rows | 0 |
| Planning time | 1.054 ms |
| Execution time | 0.798 ms |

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

| Concept | Meaning |
|---|---|
| Selectivity | How much a condition reduces the number of matching rows |
| Composite index | An index built on more than one column |
| Equality condition | A condition matching one exact value, e.g. `property_id = 1` |
| Range condition | A condition matching a span of values, e.g. `check_in_date < :date` |
| Index scan | Reads the matching index entries, then fetches the corresponding table rows if needed |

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

| Metric | Before | After |
|---|---|---|
| Scan type | Seq Scan | Seq Scan |
| Index used? | No | No |
| Rows removed | 3 | 3 |
| Buffers | 1 read | 1 hit |
| Execution time | 0.798 ms | 0.034 ms |

### Why didn't PostgreSQL use the index?

Because the `booking` table contains only three rows.

PostgreSQL's query planner estimates the cost of each possible execution strategy and picks the cheapest. For a tiny table:

- A **sequential scan** reads the table directly.
- An **index scan** has to traverse the index first, then possibly fetch the matching table rows as well.
- The overhead of using the index can be greater than simply scanning the whole table.

So PostgreSQL chose a sequential scan. This is expected behaviour, not a problem with the migration.

### Why was the execution time lower?

| Run | Execution time | Buffers |
|---|---|---|
| First (before the index) | 0.798 ms | 1 shared buffer read |
| Latest (after the index) | 0.034 ms | 1 shared buffer hit |

The latest run benefited from the table's page already being in PostgreSQL's shared buffer cache, so it didn't have to be read in again.

> **Important:** we cannot conclude that the index made the query faster, because PostgreSQL did not use it. The difference is largely explained by caching and normal measurement variability.
