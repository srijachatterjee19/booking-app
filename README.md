# Booking API

A Spring Boot REST API for creating and managing property bookings. Data is stored in PostgreSQL, with the schema managed by Flyway migrations.

A booking links an existing user to an existing property for a stay between a check-in and a check-out date. The API rejects bookings whose dates overlap another active (`PENDING` or `CONFIRMED`) booking for the same property.

## Running the server

Run all commands from the project root.

### Prerequisites

1. Start PostgreSQL (Docker):

   ```bash
   docker compose up -d
   ```

2. Create a `.env` file with your database credentials (it is gitignored):

   ```bash
   cp .env.example .env
   ```

   Then set `DB_USERNAME` and `DB_PASSWORD` in `.env`.

### Development (`dev` profile)

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Connects to the local `booking_db` database, reads credentials from `.env`, and logs SQL.

`./mvnw spring-boot:run` on its own also uses the `dev` profile, because it is set as the default in `pom.xml`.

### Production (no profile)

Build the jar, then run it with the database settings as environment variables:

```bash
./mvnw package -DskipTests

DB_URL=jdbc:postgresql://<host>:<port>/<database> \
DB_USERNAME=<username> \
DB_PASSWORD=<password> \
java -jar target/booking-api-0.0.1-SNAPSHOT.jar
```

No `.env` file is read and no SQL is logged. The app refuses to start if any of the three variables is missing.

### Tests (`test` profile)

```bash
./mvnw test
```

Integration tests activate the `test` profile themselves and use the separate `booking_test_db` database, with credentials from `.env`.

### Checking the app is running

The API is served at `http://localhost:8080/api/bookings`.

```bash
curl http://localhost:8080/actuator/health
```

## Examples

The examples use booking `1`, user `1` and property `1`. Users and properties must already exist in the database; the API has no endpoints for creating them.

### Create a booking

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{
    "userId": 1,
    "propertyId": 1,
    "checkInDate": "2026-12-10",
    "checkOutDate": "2026-12-13"
  }'
```

Response: `201 Created`

```json
{"id":1,"customerName":"Alice","propertyName":"London Apartment","checkInDate":"2026-12-10","checkOutDate":"2026-12-13","numberOfNights":3,"status":"PENDING"}
```

- The server assigns the `id`, and every new booking starts with status `PENDING`.
- `numberOfNights` is calculated from the dates; clients do not send it.
- `customerName` and `propertyName` come from the referenced user and property.
- Check-out is exclusive: a stay ending on 13 December does not overlap one starting on 13 December.

### Invalid booking: check-out not after check-in

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{
    "userId": 1,
    "propertyId": 1,
    "checkInDate": "2026-12-13",
    "checkOutDate": "2026-12-10"
  }'
```

Response: `400 Bad Request`

```json
{"error":"checkOutAfterCheckIn: Check-out date must be after check-in date"}
```

### Invalid booking: missing dates

Both dates are required.

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{"userId": 1, "propertyId": 1}'
```

Response: `400 Bad Request`

```json
{"error":"checkInDate: Check-in date is required, checkOutDate: Check-out date is required"}
```

### Property unavailable: overlapping dates

With the booking above (10–13 December) still active:

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{
    "userId": 1,
    "propertyId": 1,
    "checkInDate": "2026-12-12",
    "checkOutDate": "2026-12-15"
  }'
```

Response: `409 Conflict`

```json
{"error":"Property 1 is not available from 2026-12-12 to 2026-12-15"}
```

### Get a booking

```bash
curl -i http://localhost:8080/api/bookings/1
```

Response: `200 OK`, with the same body as the create response.

### Booking that does not exist

```bash
curl -i http://localhost:8080/api/bookings/999
```

Response: `404 Not Found`

```json
{"error":"Booking not found with id: 999"}
```

### Confirm a booking

Only `PENDING` bookings can be confirmed.

```bash
curl -i -X POST http://localhost:8080/api/bookings/1/confirm
```

Response: `200 OK`, with `"status":"CONFIRMED"`.

Confirming a booking that is not pending returns `409 Conflict`:

```json
{"error":"Only pending bookings can be confirmed"}
```

### Cancel a booking

```bash
curl -i -X PATCH http://localhost:8080/api/bookings/1/cancel
```

Response: `200 OK`, with `"status":"CANCELLED"`. A cancelled booking no longer blocks its dates.

Cancelling a booking that is already cancelled returns `409 Conflict`:

```json
{"error":"Booking is already cancelled"}
```

### List and filter bookings

```
GET /api/bookings
```

Returns a paginated list of bookings. Supports optional filters, pagination, and sorting.

| Parameter    | Type    | Description                                                  |
|--------------|---------|--------------------------------------------------------------|
| `status`     | String  | Filter by booking status                                     |
| `userId`     | Long    | Filter by user ID                                            |
| `propertyId` | Long    | Filter by property ID                                        |
| `page`       | Integer | Zero-based page number (default `0`)                         |
| `size`       | Integer | Number of results per page (default `10`, maximum `50`)      |
| `sort`       | String  | Field and direction, e.g. `id,desc` (default `id,asc`)       |

Supported booking statuses: `PENDING`, `CONFIRMED`, `CANCELLED`.

Allowed sort fields: `id`, `checkInDate`, `checkOutDate`, `numberOfNights`, `status`. Any other field, including nested fields such as `user.email`, returns `400 Bad Request`:

```json
{"error":"Invalid sort field 'user.email'. Allowed fields: checkInDate, checkOutDate, id, numberOfNights, status"}
```

Get all bookings:

```
GET /api/bookings
```

Filter by status:

```
GET /api/bookings?status=PENDING
```

Filter by user:

```
GET /api/bookings?userId=1
```

Filter by property:

```
GET /api/bookings?propertyId=1
```

Combine filters with pagination:

```
GET /api/bookings?status=PENDING&userId=1&page=0&size=5
```

Sort by check-in date, newest first:

```
GET /api/bookings?sort=checkInDate,desc
```

Sort by several fields, in the order given:

```
GET /api/bookings?sort=status,desc&sort=checkInDate,asc
```

Example response structure:

```json
{
  "content": [
    {
      "id": 1,
      "customerName": "Alice",
      "propertyName": "London Apartment",
      "checkInDate": "2026-12-10",
      "checkOutDate": "2026-12-13",
      "numberOfNights": 3,
      "status": "PENDING"
    }
  ],
  "totalElements": 1,
  "totalPages": 1,
  "size": 5,
  "number": 0,
  "numberOfElements": 1,
  "first": true,
  "last": true,
  "empty": false
}
```

The response also includes `pageable` and `sort` metadata objects.

### Error responses

All errors return a JSON body with a single `error` field.

| Status | When |
|---|---|
| `400 Bad Request` | Validation failure, invalid sort field, malformed JSON, invalid parameter value (e.g. `?status=FOO`) |
| `404 Not Found` | Booking, user or property does not exist, or unknown URL |
| `405 Method Not Allowed` | Unsupported HTTP method |
| `409 Conflict` | Overlapping dates, or an invalid status change |
| `500 Internal Server Error` | Unexpected server error. The body is always `{"error":"Internal Server Error"}`; details are logged, never returned. |

### Health check

```bash
curl -i http://localhost:8080/actuator/health
```

Response: `200 OK`

```json
{"groups":["liveness","readiness"],"status":"UP"}
```

Only the overall status is shown; database and other component details are not exposed.

Health checks are provided by Spring Boot Actuator (`spring-boot-starter-actuator`). With the default settings, `health` is the only actuator endpoint exposed over HTTP:

```bash
curl http://localhost:8080/actuator
```

```json
{
  "_links": {
    "self": {"href": "http://localhost:8080/actuator", "templated": false},
    "health": {"href": "http://localhost:8080/actuator/health", "templated": false},
    "health-path": {"href": "http://localhost:8080/actuator/health/{*path}", "templated": true}
  }
}
```

#### When the database is down

The health check includes a database check. Tested by stopping PostgreSQL (`docker stop booking-postgres`) while the app was running:

| Request | Database up | Database down |
|---|---|---|
| `GET /actuator/health` | `200` `{"groups":["liveness","readiness"],"status":"UP"}` | `503` `{"groups":["liveness","readiness"],"status":"DOWN"}` |
| `GET /actuator/health/liveness` | `200` `{"status":"UP"}` | `200` `{"status":"UP"}` |
| `GET /actuator/health/readiness` | `200` `{"status":"UP"}` | `503` `{"status":"DOWN"}` |
| `GET /api/bookings` | `200` | `500` `{"error":"Internal Server Error"}` |

- **Overall health goes `DOWN` with `503`.** The response does not say why; the reason is logged instead (`DataSourceHealthIndicator : DataSource health check failed`).
- **Requests wait up to the connection timeout before failing.** Each request waits that long for a database connection: 30 seconds with HikariCP's default, which production uses, or 5 seconds in the `dev` profile (see [Connection timeout](#connection-timeout)).
- **API errors stay generic.** The `500` is logged at ERROR with its cause (`CannotCreateTransactionException: Could not open JPA EntityManager for transaction`), and the response body contains no details.
- **Recovery is automatic.** After restarting PostgreSQL (`docker start booking-postgres`), health returned to `UP` on the first request and the API worked again, without restarting the app. The connection pool replaced the dead connections, which is what the `HikariPool-1 - Failed to validate connection` warnings in the log show.

#### Liveness and readiness

The two health groups are configured in `application.properties`:

```properties
management.endpoint.health.group.readiness.include=readinessState,db
management.endpoint.health.group.liveness.include=livenessState
```

- **Readiness** (should this instance receive traffic?) includes PostgreSQL (`db`). An instance that cannot reach its database reports `DOWN`, so a load balancer stops sending it requests it could only answer with `500`.
- **Liveness** (should this instance be restarted?) deliberately excludes PostgreSQL. Restarting the app would not fix a database outage, so the database must not make liveness fail. This matches Spring Boot's default; it is set explicitly to record the decision.

By default Spring Boot includes the database in neither group. Before this configuration, readiness stayed `UP` while the database was down.

Tested by stopping and restarting PostgreSQL while the app was running:

| Scenario | `/actuator/health` | `/actuator/health/liveness` | `/actuator/health/readiness` |
|---|---|---|---|
| App and DB running | `UP` (200) | `UP` (200) | `UP` (200) |
| DB stopped | `DOWN` (503) | `UP` (200) | `DOWN` (503) |
| DB restarted | `UP` (200) | `UP` (200) | `UP` (200) |

- **No details are exposed:** with the database stopped, readiness returned only `{"status":"DOWN"}`.
- **Liveness answers immediately,** because it does not touch the database. Health and readiness wait for the connection pool's timeout before reporting `DOWN`. A readiness probe's own timeout must be longer than the pool timeout.
- **Recovery is automatic:** after PostgreSQL restarted, readiness returned to `UP` within about 4 seconds, without restarting the app.

#### Connection timeout

HikariCP's `connection-timeout` is the maximum time, in milliseconds, a caller waits for a pooled connection before failing. The default is 30000 (30 seconds), so during a database outage every health check and request waited 30 seconds before failing.

The `dev` profile shortens it in `application-dev.properties`:

```properties
spring.datasource.hikari.connection-timeout=5000
```

It is set only in the `dev` profile. The common `application.properties`, used in production, keeps HikariCP's 30-second default.

Tested by repeating the outage test with the `dev` profile:

| Test | Expected | Measured |
|---|---|---|
| PostgreSQL running | Readiness `UP` | `UP` (200) in 0.17 s |
| PostgreSQL stopped | Readiness `DOWN` within about 5 s | `DOWN` (503) in 0.02 s on the first request, then 5.01 s |
| PostgreSQL stopped | Liveness stays `UP` and responds immediately | `UP` (200) in under 0.01 s |
| PostgreSQL restarted | Readiness returns to `UP` | `UP` 4.3 s after `docker start`, with no app restart |

The log confirms the new limit:

```
Connection is not available, request timed out after 5005ms (total=0, active=0, idle=0, waiting=0)
```

**5 seconds is the maximum wait, not a fixed time.** The measured time depends on the state of the connection pool:

- **First request after the outage (0.02 s):** the pool still held connections that PostgreSQL had just closed while shutting down, so the error came back immediately.
- **Later requests (5.01 s):** the pool was empty, so each request waited the full timeout trying to open a new connection.

## Entity relationships

Each `Booking` references a `User` and a `Property`:

```java
@ManyToOne(fetch = FetchType.LAZY, optional = false)
@JoinColumn(name = "user_id", nullable = false)
private User user;

@ManyToOne(fetch = FetchType.LAZY, optional = false)
@JoinColumn(name = "property_id", nullable = false)
private Property property;
```

- `@ManyToOne` means multiple bookings can reference the same user or property.
- `FetchType.LAZY` means the associated entity is not necessarily loaded immediately when the booking is fetched.
- `@JoinColumn` specifies the foreign-key column in the booking table.
- `optional = false` and `nullable = false` express that each booking must have both relationships.
