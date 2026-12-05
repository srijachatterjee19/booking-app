# Booking API

A Spring Boot REST API for creating and managing property bookings. Data is stored in PostgreSQL, with the schema managed by Flyway migrations. Property availability is cached in Redis.

A booking links an existing user to an existing property for a stay between a check-in and a check-out date. The API rejects bookings whose dates overlap another active (`PENDING` or `CONFIRMED`) booking for the same property.

### Tech stack

| Part | Technology |
|---|---|
| Language and framework | Java 17, Spring Boot 4.1 (Web, Data JPA, Validation, Actuator) |
| Database | PostgreSQL 16, schema managed by Flyway |
| Cache | Redis 7 (`spring-boot-starter-data-redis`), for property availability |
| API documentation | Springdoc OpenAPI 3.2.0 |
| Frontend | React 19 with Vite 7 (in `frontend/`) |
| Build, containers and CI | Maven wrapper, Docker, Docker Compose, GitHub Actions |

## Running the server

Run all commands from the project root.

### Prerequisites

1. Start PostgreSQL and Redis (Docker):

   ```bash
   docker compose up -d postgres redis
   ```

   Name the two services: a plain `docker compose up -d` also starts the `app` container, which takes port 8080 (see [Docker Compose](#docker-compose)).

   | Service | Address from the host |
   |---|---|
   | PostgreSQL | `localhost:5433` |
   | Redis | `localhost:6379` |

2. Create a `.env` file with your database credentials (it is gitignored):

   ```bash
   cp .env.example .env
   ```

   Then set `DB_USERNAME` and `DB_PASSWORD` in `.env`.

### Development (`dev` profile)

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Connects to the local `booking_db` database, reads credentials from `.env`, logs SQL, and serves the API documentation (see [API documentation](#api-documentation)).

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

No `.env` file is read, no SQL is logged, and the API documentation is disabled. The app refuses to start if any of the three variables is missing.

Redis is configured with `REDIS_HOST` and `REDIS_PORT`, which default to `localhost` and `6379`. They are optional: if Redis cannot be reached, availability is served from PostgreSQL (see [Redis error metric](#redis-error-metric)).

### Tests (`test` profile)

```bash
./mvnw test
```

Integration tests activate the `test` profile themselves and use the separate `booking_test_db` database, with credentials from `.env`. Redis must also be running on `localhost:6379`, for `RedisConnectionTest` and the cache integration tests.

| Test class | What it covers |
|---|---|
| `BookingServiceImplTest` | Booking service logic (unit) |
| `BookingControllerIntegrationTest` | HTTP endpoints, validation and error responses |
| `BookingPersistenceIntegrationTest` | Entity mapping against PostgreSQL |
| `BookingAvailabilityRepositoryIntegrationTest` | The overlap and availability queries |
| `BookingConcurrencyIntegrationTest` | Two overlapping bookings created at the same time |
| `BookingOptimisticLockingIntegrationTest` | Two updates to the same booking (`@Version`) |
| `AvailabilityServiceTest`, `AvailabilityCacheServiceTest`, `AvailabilityCacheKeyTest` | Availability caching and its metrics (unit) |
| `AvailabilityCacheLockIntegrationTest` | The Redis cache loader lock |
| `AvailabilityCacheInvalidationIntegrationTest` | Cache eviction after a booking commits |
| `RedisConnectionTest` | The app can reach Redis |

### Checking the app is running

The API is served at `http://localhost:8080/api/bookings`.

```bash
curl http://localhost:8080/actuator/health
```

## Docker

The application can be packaged as a Docker image using the `Dockerfile` in the project root. `compose.yaml` runs both PostgreSQL and the application (see [Docker Compose](#docker-compose)).

### Build and run

```bash
docker build -t booking-api:local .

docker run --rm -p 8080:8080 \
  -e DB_URL=jdbc:postgresql://host.docker.internal:5433/booking_db \
  -e DB_USERNAME=booking_user \
  -e DB_PASSWORD=<password> \
  booking-api:local
```

`host.docker.internal` lets the container reach the PostgreSQL container published on the host's port `5433` (Docker Desktop on macOS and Windows).

### Dockerfile: multi-stage build

- **Dependency caching:** `pom.xml` and the wrapper are copied before `src`, and dependencies are downloaded in their own layer (`dependency:go-offline`). Code-only changes reuse the cached dependencies.
- **Tests are not run in the image build:** the integration tests need PostgreSQL, which is not available during `docker build`. Run `./mvnw test` separately.
- **Exact jar name:** the build copies `target/booking-api-0.0.1-SNAPSHOT.jar` by name rather than with a wildcard. Update it if the pom's `artifactId` or `version` changes.
- **Pinned base images:** both images are pinned to a patch release and its digest (`tag@sha256:...`), so every build uses exactly the same images. Upgrades are deliberate: update both the tag and the digest.

### .dockerignore: build context

`.dockerignore` keeps unnecessary and sensitive files out of the build context, so they are never sent to Docker and cannot end up in an image layer.

Only `Dockerfile`, `.dockerignore`, `pom.xml`, `mvnw`, `mvnw.cmd`, `.mvn/` and `src/` are sent to Docker. Excluding `*.md` is a project-specific choice: this build only needs the Maven wrapper, POM and source.

## Production readiness

The Docker image is designed for production use:

- **The Maven build environment isn't in the final image.** The multi-stage build compiles with Maven and a full JDK, but the runtime stage starts from a JRE-only image and copies in only the executable jar. Maven, the JDK compiler, the source code and downloaded dependencies stay in the discarded build stage.
- **The runtime user is non-root.** The runtime stage creates a dedicated system user, `spring`, and switches to it with `USER spring` before starting the app.
- **The image contains no configured database credentials.** `.env` is excluded from the build context, and the Dockerfile sets no `DB_URL`, `DB_USERNAME` or `DB_PASSWORD`. They must be supplied when the container starts (`docker run -e ...`, or Compose).
- **The image has no Spring profile hardcoded.** The Dockerfile does not set `SPRING_PROFILES_ACTIVE`, so the container uses the production configuration in `application.properties`: no `.env` file, no SQL logging, and Swagger UI and the OpenAPI spec disabled.

To check these against a built image:

```bash
# Runtime user: expect "spring"
docker image inspect booking-api:local --format '{{.Config.User}}'

# No Maven or JDK compiler in the runtime image: expect "not found" for both
docker run --rm --entrypoint sh booking-api:local -c 'command -v mvn || echo "mvn not found"; command -v javac || echo "javac not found"'

# No credentials or profile baked into the image: expect no DB_* or SPRING_PROFILES_ACTIVE
docker image inspect booking-api:local --format '{{range .Config.Env}}{{println .}}{{end}}'
```

Verified against the image built by Docker Compose (`booking-api-app`):

| Check | Result |
|---|---|
| Runtime user | `spring` |
| Maven / JDK compiler in the image | `mvn not found`, `javac not found` |
| Environment variables in the image | Only Java and locale settings (`PATH`, `JAVA_HOME`, `JAVA_VERSION`, `LANG`, ...); no `DB_*`, no `SPRING_PROFILES_ACTIVE` |
| Contents of `/app` | `app.jar` only |

### Docker Compose

`compose.yaml` runs three services:

| Service | Container | Purpose |
|---|---|---|
| `postgres` | `booking-postgres` | PostgreSQL 16, with a health check and a named volume |
| `redis` | `booking-redis` | Redis 7, with a health check, append-only persistence (`--appendonly yes`) and the named volume `redis_data` |
| `app` | `booking-api` | The application, built from the `Dockerfile` |

The `app` service waits for both `postgres` and `redis` to be healthy, and connects to Redis with `REDIS_HOST=redis` and `REDIS_PORT=6379`.

Start all three:

```bash
docker compose up --build
```

#### How it is configured

- **The app connects over the Compose network.** `DB_URL` is `jdbc:postgresql://postgres:5432/booking_db`: the `postgres` service name and the container's own port. `localhost:5433` is only for tools and for running the app outside Docker.
- **The app waits for a healthy database,** not just a started container: `depends_on` uses `condition: service_healthy`, backed by a `pg_isready` health check every 5 seconds.
- **No passwords in the file.** `DB_USERNAME` and `DB_PASSWORD` come from `.env` or the shell (`${DB_PASSWORD:?...}`). If either is missing, Compose refuses to start with `DB_USERNAME is not set` rather than starting with blank credentials.
- **Data survives container recreation.** PostgreSQL stores its data in the named volume `booking-api_booking_data`. This is the same volume used before the app service was added, so existing data in `booking_db` and `booking_test_db` was kept.
- **The app runs in production mode.** Compose sets no Spring profile, so the container uses the production configuration.

#### Verified

After `docker compose up --build`:

| Check | Result |
|---|---|
| PostgreSQL health | `healthy` |
| App container | `running`, 0 restarts |
| `GET /actuator/health` | `200` `{"groups":["liveness","readiness"],"status":"UP"}` |
| `GET /actuator/health/readiness` | `200` `{"status":"UP"}` |
| `GET /api/bookings` | `200`, with the existing booking data |
| `docker exec booking-api whoami` | `spring` |
| `GET /v3/api-docs` | `404` (API docs disabled in production) |
| ERROR lines in the app log | 0 |

The app's startup log confirms the configuration:

```
No active profile set, falling back to 1 default profile: "default"
Database: jdbc:postgresql://postgres:5432/booking_db
Started BookingApiApplication in 12.122 seconds
```

#### Data persistence

Tested that data survives the containers being removed and recreated:

| Step | Result |
|---|---|
| 1. Create a booking (`POST /api/bookings`) | `201 Created`: user 1, property 1, 2028-06-10 to 2028-06-14, 4 nights, `PENDING` |
| 2. Record its ID | `4` |
| 3. `docker compose down` (without `-v`) | Both containers and the `booking-api_default` network removed; volume `booking-api_booking_data` kept |
| 4. `docker compose up -d` | New containers created. Compose waited for `booking-postgres` to report `Healthy` before starting `booking-api` |
| 5. `GET /api/bookings/4` | `200 OK`, response identical to the one from step 1 |

- **Only the containers were replaced.** The `booking-api` container had a new start time, while the volume kept its original creation date, so the data came from the same volume.
- **The named volume is what preserves the data.** `docker compose down` removes containers and the network but keeps named volumes.
- **`docker compose down -v` deletes the data.** The `-v` flag also removes the named volume, and with it every database in it (`booking_db` and `booking_test_db`). Only use it to deliberately start from an empty database.
- **The health-check wait works on a real start:** Compose showed `Waiting`, then `Healthy`, and only then started the app.

#### Things to know

- **Port 8080 must be free.** Stop any copy of the app running locally (`./mvnw spring-boot:run`) before `docker compose up`, or the `app` container cannot bind the port.
- **Swagger UI is not available in the container,** because it runs the production configuration. Use `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev` for API documentation.
- **The app has no Docker health check yet.** Compose knows when PostgreSQL is healthy but only knows that the app container is running. The actuator endpoints could be used for this later.

## API documentation

The API is self-documenting with OpenAPI, generated by [Springdoc](https://springdoc.org/) (`springdoc-openapi-starter-webmvc-ui` 3.2.0, the Springdoc line for Spring Boot 4).

### Where it is available

| Environment                 | How it is run                                           | Swagger UI and OpenAPI spec |
| --------------------------- | ------------------------------------------------------- | --------------------------- |
| Development (`dev` profile) | `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev` | **Available**               |
| Production (no profile)     | `java -jar target/booking-api-0.0.1-SNAPSHOT.jar`       | Not available (`404`)       |
| Tests (`test` profile)      | `./mvnw test`                                           | Not available               |

The documentation can only be accessed in development.

### URLs

Start the app with the `dev` profile, then open in a browser:

| What                | URL                                   |
| ------------------- | ------------------------------------- |
| Swagger UI          | http://localhost:8080/swagger-ui.html |
| OpenAPI spec (JSON) | http://localhost:8080/v3/api-docs     |
| Health              | http://localhost:8080/actuator/health |
| Bookings            | http://localhost:8080/api/bookings    |

`/swagger-ui.html` redirects to `/swagger-ui/index.html`. In Swagger UI, open an endpoint, click **Try it out**, then **Execute** to send a real request.

### Enabled only in development

The documentation is useful during development, but the full endpoint map should not be exposed publicly. It is therefore disabled by default and enabled only in the `dev` profile:

| File                                  | `springdoc.api-docs.enabled` | `springdoc.swagger-ui.enabled` |
| ------------------------------------- | ---------------------------- | ------------------------------ |
| `application.properties` (production) | `false`                      | `false`                        |
| `application-dev.properties`          | `true`                       | `true`                         |
| `application-test.properties`         | inherits `false`             | inherits `false`               |

Verified by running the app both ways:

| URL                      | Dev (`./mvnw spring-boot:run`)   | Production (`java -jar`, no profile) |
| ------------------------ | -------------------------------- | ------------------------------------ |
| `/v3/api-docs`           | `200`, OpenAPI 3.1.0             | `404`                                |
| `/swagger-ui.html`       | `302` → `/swagger-ui/index.html` | `404`                                |
| `/swagger-ui/index.html` | `200`                            | `404`                                |
| `/actuator/health`       | `200`                            | `200`                                |
| `/api/bookings`          | `200`                            | `200`                                |

If the Swagger URLs return `404` locally, check that the app is running with the `dev` profile: the startup log should show `The following 1 profile is active: "dev"`.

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
{
  "id": 1,
  "customerName": "Alice",
  "propertyName": "London Apartment",
  "checkInDate": "2026-12-10",
  "checkOutDate": "2026-12-13",
  "numberOfNights": 3,
  "status": "PENDING"
}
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
{ "error": "checkOutAfterCheckIn: Check-out date must be after check-in date" }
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
{
  "error": "checkInDate: Check-in date is required, checkOutDate: Check-out date is required"
}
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
{ "error": "Property 1 is not available from 2026-12-12 to 2026-12-15" }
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
{ "error": "Booking not found with id: 999" }
```

### Confirm a booking

Only `PENDING` bookings can be confirmed.

```bash
curl -i -X POST http://localhost:8080/api/bookings/1/confirm
```

Response: `200 OK`, with `"status":"CONFIRMED"`.

Confirming a booking that is not pending returns `409 Conflict`:

```json
{ "error": "Only pending bookings can be confirmed" }
```

### Cancel a booking

```bash
curl -i -X PATCH http://localhost:8080/api/bookings/1/cancel
```

Response: `200 OK`, with `"status":"CANCELLED"`. A cancelled booking no longer blocks its dates.

Cancelling a booking that is already cancelled returns `409 Conflict`:

```json
{ "error": "Booking is already cancelled" }
```

### Check property availability

```bash
curl -i "http://localhost:8080/api/properties/1/availability?checkIn=2026-12-09&checkOut=2026-12-12"
```

Response: `200 OK`

```json
{
  "propertyId": 1,
  "checkInDate": "2026-12-09",
  "checkOutDate": "2026-12-12",
  "available": false,
  "unavailableDates": ["2026-12-10", "2026-12-11"]
}
```

- `unavailableDates` lists the nights in the requested range that an active (`PENDING` or `CONFIRMED`) booking already covers. Check-out is exclusive, as for bookings.
- `available` is `true` only when `unavailableDates` is empty.
- Results are cached in Redis per property and month for 6 hours, and evicted when a booking is created or cancelled (see [Cache consistency guarantees](#cache-consistency-guarantees)).
- The answer is informational only: `POST /api/bookings` checks overlaps again in PostgreSQL.

| Request | Response |
|---|---|
| Property does not exist | `404` `{"error":"Not Found"}` |
| `checkOut` not after `checkIn` | `400` `{"error":"Bad Request"}` |
| `checkIn` or `checkOut` missing, or not a `YYYY-MM-DD` date | `400` `{"error":"Bad Request"}` |

### List and filter bookings

```
GET /api/bookings
```

Returns a paginated list of bookings. Supports optional filters, pagination, and sorting.

| Parameter    | Type    | Description                                             |
| ------------ | ------- | ------------------------------------------------------- |
| `status`     | String  | Filter by booking status                                |
| `userId`     | Long    | Filter by user ID                                       |
| `propertyId` | Long    | Filter by property ID                                   |
| `page`       | Integer | Zero-based page number (default `0`)                    |
| `size`       | Integer | Number of results per page (default `10`, maximum `50`) |
| `sort`       | String  | Field and direction, e.g. `id,desc` (default `id,asc`)  |

Supported booking statuses: `PENDING`, `CONFIRMED`, `CANCELLED`.

Allowed sort fields: `id`, `checkInDate`, `checkOutDate`, `numberOfNights`, `status`. Any other field, including nested fields such as `user.email`, returns `400 Bad Request`:

```json
{
  "error": "Invalid sort field 'user.email'. Allowed fields: checkInDate, checkOutDate, id, numberOfNights, status"
}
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

| Status                      | When                                                                                                                 |
| --------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| `400 Bad Request`           | Validation failure, invalid sort field, malformed JSON, invalid parameter value (e.g. `?status=FOO`)                 |
| `404 Not Found`             | Booking, user or property does not exist, or unknown URL                                                             |
| `405 Method Not Allowed`    | Unsupported HTTP method                                                                                              |
| `409 Conflict`              | Overlapping dates, or an invalid status change                                                                       |
| `500 Internal Server Error` | Unexpected server error. The body is always `{"error":"Internal Server Error"}`; details are logged, never returned. |

### Health check

```bash
curl -i http://localhost:8080/actuator/health
```

Response: `200 OK`

```json
{ "groups": ["liveness", "readiness"], "status": "UP" }
```

Only the overall status is shown; database and other component details are not exposed.

Health checks are provided by Spring Boot Actuator (`spring-boot-starter-actuator`). With the default settings, `health` is the only actuator endpoint exposed over HTTP:

```bash
curl http://localhost:8080/actuator
```

```json
{
  "_links": {
    "self": { "href": "http://localhost:8080/actuator", "templated": false },
    "health": {
      "href": "http://localhost:8080/actuator/health",
      "templated": false
    },
    "health-path": {
      "href": "http://localhost:8080/actuator/health/{*path}",
      "templated": true
    }
  }
}
```

#### When the database is down

The health check includes a database check. Tested by stopping PostgreSQL (`docker stop booking-postgres`) while the app was running:

| Request                          | Database up                                               | Database down                                               |
| -------------------------------- | --------------------------------------------------------- | ----------------------------------------------------------- |
| `GET /actuator/health`           | `200` `{"groups":["liveness","readiness"],"status":"UP"}` | `503` `{"groups":["liveness","readiness"],"status":"DOWN"}` |
| `GET /actuator/health/liveness`  | `200` `{"status":"UP"}`                                   | `200` `{"status":"UP"}`                                     |
| `GET /actuator/health/readiness` | `200` `{"status":"UP"}`                                   | `503` `{"status":"DOWN"}`                                   |
| `GET /api/bookings`              | `200`                                                     | `500` `{"error":"Internal Server Error"}`                   |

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

| Scenario           | `/actuator/health` | `/actuator/health/liveness` | `/actuator/health/readiness` |
| ------------------ | ------------------ | --------------------------- | ---------------------------- |
| App and DB running | `UP` (200)         | `UP` (200)                  | `UP` (200)                   |
| DB stopped         | `DOWN` (503)       | `UP` (200)                  | `DOWN` (503)                 |
| DB restarted       | `UP` (200)         | `UP` (200)                  | `UP` (200)                   |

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

| Test                 | Expected                                     | Measured                                                 |
| -------------------- | -------------------------------------------- | -------------------------------------------------------- |
| PostgreSQL running   | Readiness `UP`                               | `UP` (200) in 0.17 s                                     |
| PostgreSQL stopped   | Readiness `DOWN` within about 5 s            | `DOWN` (503) in 0.02 s on the first request, then 5.01 s |
| PostgreSQL stopped   | Liveness stays `UP` and responds immediately | `UP` (200) in under 0.01 s                               |
| PostgreSQL restarted | Readiness returns to `UP`                    | `UP` 4.3 s after `docker start`, with no app restart     |

The log confirms the new limit:

```
Connection is not available, request timed out after 5005ms (total=0, active=0, idle=0, waiting=0)
```

**5 seconds is the maximum wait, not a fixed time.** The measured time depends on the state of the connection pool:

- **First request after the outage (0.02 s):** the pool still held connections that PostgreSQL had just closed while shutting down, so the error came back immediately.
- **Later requests (5.01 s):** the pool was empty, so each request waited the full timeout trying to open a new connection.

## Redis error metric

Redis failures never fail a request: reads fall back to PostgreSQL, and failed writes, invalidations and lock calls are logged and skipped. Because they are handled silently, they are counted so an outage shows up in metrics, not only in the logs.

| Metric                            | Type    | Tag         |
| --------------------------------- | ------- | ----------- |
| `availability.cache.redis.errors` | Counter | `operation` |

The counter is incremented whenever a Redis call in `AvailabilityCacheService` throws a `DataAccessException`. The `operation` tag says which kind of call failed:

| `operation`  | Counted when this fails                                            | Effect of the failure                                       |
| ------------ | ------------------------------------------------------------------ | ----------------------------------------------------------- |
| `read`       | Reading a cached month, or reading a month's generation            | Request falls back to PostgreSQL                            |
| `write`      | Writing a month to the cache, or deleting a corrupt cache entry    | Response is still returned; the next request misses again   |
| `invalidate` | Evicting a month after a booking commits (`evictMonth`)            | **Stale availability may be served until the TTL expires**  |
| `lock`       | Acquiring or releasing the cache loader lock                       | Request falls back to PostgreSQL; an unreleased lock expires after 30 s |

All four tag values are registered at startup, so they report `0` before any failure. A cache miss (key not found) is normal behaviour and is not counted.

`invalidate` is the one to alert on: unlike the others, it can leave wrong data in the cache.

### Viewing it

The metrics endpoint is exposed only in the `dev` profile (`management.endpoints.web.exposure.include=health,metrics`):

```bash
# Total across all operations
curl http://localhost:8080/actuator/metrics/availability.cache.redis.errors

# One operation
curl "http://localhost:8080/actuator/metrics/availability.cache.redis.errors?tag=operation:invalidate"
```

```json
{
  "name": "availability.cache.redis.errors",
  "description": "Redis operations that failed with a DataAccessException",
  "measurements": [{ "statistic": "COUNT", "value": 1.0 }],
  "availableTags": [{ "tag": "operation", "values": ["lock", "read", "invalidate", "write"] }]
}
```

### Tested

**Unit tests** (`AvailabilityCacheServiceTest`): each operation's failure increments only its own tag; successful calls and cache misses increment nothing; all tags start at `0`.

**Manually,** with the app running in the `dev` profile and Redis stopped with `docker stop booking-redis`:

| Test                                     | Expected                                       | Measured                                   |
| ---------------------------------------- | ---------------------------------------------- | ------------------------------------------ |
| Redis running, availability request      | All tags `0`                                   | All `0`                                    |
| Redis stopped, 3 availability requests   | `200` from PostgreSQL; `read` and `lock` rise  | All `200`; `read` = 153, `lock` = 3        |
| Redis stopped, create a booking          | `201`; `invalidate` = 1                        | `201`; `invalidate` = 1                    |
| Redis stopped                            | `write` stays `0` (no load reaches the write)  | `0`                                        |

**Why `read` rises by about 50 per request:** when Redis is down, the lock cannot be acquired, so `AvailabilityService` treats it as contention and polls the cache (`CACHE_WAIT_ATTEMPTS` = 50, every 100 ms) before falling back to PostgreSQL. Every poll is a real failed read and is counted. This also means **each availability request takes about 5 s while Redis is down** (measured: 5.28 s).

## Cache invalidation metric

After a booking is created or cancelled, the months it covers are evicted from Redis. The outcome of each month's eviction is counted:

| Metric                             | Type    | Tag                            |
| ---------------------------------- | ------- | ------------------------------ |
| `availability.cache.invalidations` | Counter | `outcome` = `success` / `failure` |

One booking spanning two months produces two invalidations. A `failure` means the month may now serve stale availability until its TTL expires (see [Cache consistency guarantees](#cache-consistency-guarantees)). Each failure is also counted in `availability.cache.redis.errors{operation=invalidate}`; this metric adds the successes, so the failure rate can be calculated.

```bash
curl "http://localhost:8080/actuator/metrics/availability.cache.invalidations?tag=outcome:failure"
```

Tested manually in the `dev` profile:

| Test                          | Expected                       | Measured                  |
| ----------------------------- | ------------------------------ | ------------------------- |
| Create a booking, Redis up    | `201`; `success` = 1           | `201`; `success` = 1      |
| Create a booking, Redis down  | `201`; `failure` = 1           | `201`; `failure` = 1      |

The booking is committed in both cases: an invalidation failure never turns a successful booking into an error.

## PostgreSQL query timer

On a cache miss, `AvailabilityService` loads the month from PostgreSQL. The query is timed:

| Metric                         | Type  | Measures                                                   |
| ------------------------------ | ----- | ---------------------------------------------------------- |
| `availability.database.query`  | Timer | `findBookingDateRangesForAvailability`, the monthly query  |

Only the query is timed, not the date expansion or the cache write after it. Failed queries are timed too, so a slow timeout still shows up. Cache hits do not touch PostgreSQL and are not recorded.

A timer reports three statistics: `COUNT` (queries), `TOTAL_TIME` and `MAX` (both in seconds). Average latency is `TOTAL_TIME / COUNT`.

```bash
curl http://localhost:8080/actuator/metrics/availability.database.query
```

Tested manually: three requests for uncached months, then a repeat of the first:

```json
"measurements": [
  { "statistic": "COUNT",      "value": 3.0 },
  { "statistic": "TOTAL_TIME", "value": 0.0318 },
  { "statistic": "MAX",        "value": 0.0228 }
]
```

Three queries (the repeat was a cache hit), averaging about 11 ms. The 23 ms maximum was the first query after startup.

## Cache consistency guarantees

**PostgreSQL is the source of truth. Redis is an optimisation for reading availability and is never used to decide whether a booking is allowed.**

### What uses the cache

| Operation                                   | Reads Redis? | Decided by                                                      |
| ------------------------------------------- | ------------ | --------------------------------------------------------------- |
| `GET /api/properties/{id}/availability`     | Yes          | Redis if cached, otherwise PostgreSQL                           |
| `POST /api/bookings` (create)               | No           | PostgreSQL overlap query, under a row lock on the property      |
| Cancel / confirm                            | No           | PostgreSQL, with optimistic locking (`@Version`)                |

So the cache can make the availability endpoint show **out-of-date** data, but it cannot cause a double-booking. The worst outcomes of a stale read are:

- A date shows as free but has just been booked: the booking request is rejected with `409 Conflict`.
- A date shows as booked but has just been cancelled: the user does not try to book it until the cache is refreshed.

### Concurrent bookings

- **Two bookings for overlapping dates:** `createBooking` locks the property row (`SELECT ... FOR UPDATE`) before checking for overlaps. The second transaction waits for the first to commit, then sees its booking and is rejected with `409`. Tested in `BookingConcurrencyIntegrationTest`.
- **Two changes to the same booking:** the `@Version` column makes the later update fail with `409` instead of overwriting the first. Tested in `BookingOptimisticLockingIntegrationTest`.
- **Cache invalidation runs only after commit** (`@TransactionalEventListener(phase = AFTER_COMMIT)`). A rolled-back booking never evicts the cache, and a reader can never cache data from a transaction that later rolls back.
- **Confirming a booking does not invalidate the cache.** `PENDING` and `CONFIRMED` bookings both block dates, so confirmation does not change availability.

### Concurrent cache reads and rebuilds

| Race                                                         | Protection                                                                                         | Guarantee                                                       |
| ------------------------------------------------------------ | -------------------------------------------------------------------------------------------------- | --------------------------------------------------------------- |
| Many requests miss the same month at once (stampede)         | Redis lock (`SET NX`, 30 s TTL); one request loads, the others wait up to 5 s for the cache       | Usually one PostgreSQL query (load test: 50 requests, 1 query)  |
| A slow loader reads old data, a booking invalidates, the loader then writes | Generation number: invalidation increments it; the write is applied only if it is unchanged (Lua script) | Stale data from before the invalidation is never written        |
| The lock expires while its owner is still loading            | A second loader may run; both writes go through the generation check                               | Extra query, but no stale write                                 |
| A waiting request gives up after 5 s                         | Loads from PostgreSQL itself and does **not** write to the cache                                   | Correct response; cache left to the lock owner                  |

### Failures and delayed invalidation

| Scenario                                                         | What happens                                                                                     | Staleness                                    | Visible in                                         |
| ---------------------------------------------------------------- | ------------------------------------------------------------------------------------------------ | -------------------------------------------- | -------------------------------------------------- |
| Normal operation                                                 | Booking commits, then its months are evicted                                                     | Milliseconds between commit and eviction     | `invalidations{outcome=success}`                   |
| Redis down for reads                                             | Every request is served from PostgreSQL (after about 5 s, see [Redis error metric](#redis-error-metric)) | None, but slower                             | `redis.errors{operation=read,lock}`                |
| Redis down for writes                                            | Response is still returned; the month is not cached                                              | None                                         | `redis.errors{operation=write}`                    |
| **Redis fails during invalidation**                              | Booking is committed; eviction is logged at ERROR and skipped                                    | **Up to the TTL (6 h)** once Redis is back   | `invalidations{outcome=failure}`, ERROR log        |
| **App crashes between commit and the `AFTER_COMMIT` listener**   | Booking is committed; eviction never runs                                                        | **Up to the TTL (6 h)**                      | **Nothing:** no metric or log records it           |
| Redis restarts                                                   | Redis keeps its data across restarts (`--appendonly yes`), so entries that missed an eviction while it was down come back | Up to the TTL                                | `invalidations{outcome=failure}` during the outage |

**The guarantee, in one line:** availability reads are eventually consistent with PostgreSQL. Normally the delay is milliseconds. If an invalidation is lost, it is at most the cache TTL (`app.cache.availability.ttl`, 6 hours). Bookings themselves are always strongly consistent, because they never rely on the cache.

### Known gap

A lost invalidation is not retried. To make it recoverable, write an outbox row in the same transaction as the booking and have a background worker evict the cache, marking the row done only after Redis confirms. That would also cover the crash case, which is currently invisible. Lowering the TTL is the simpler alternative: it shortens the worst case, at the cost of more PostgreSQL queries.

## Testing the cache metrics manually

### Start everything

```bash
docker compose up -d postgres redis
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Run the commands below in a second terminal.

### Check the metrics exist

All of them start at `0`:

```bash
curl http://localhost:8080/actuator/metrics/availability.database.query
curl http://localhost:8080/actuator/metrics/availability.cache.invalidations
curl http://localhost:8080/actuator/metrics/availability.cache.redis.errors
```

### Test the PostgreSQL timer

Request a month that isn't cached yet, then request it again:

```bash
curl "http://localhost:8080/api/properties/1/availability?checkIn=2029-01-10&checkOut=2029-01-12"
curl "http://localhost:8080/api/properties/1/availability?checkIn=2029-01-10&checkOut=2029-01-12"
curl http://localhost:8080/actuator/metrics/availability.database.query
```

✅ `COUNT` should be `1`, not `2`, because the second request is served from Redis. `TOTAL_TIME` and `MAX` should be above `0` (they are in seconds).

If you repeat the test, pick a new month (`2029-02`, `2029-03`, …), because months you've already requested are cached for 6 hours.

### Test a successful invalidation

Create a booking while Redis is up:

```bash
curl -X POST http://localhost:8080/api/bookings \
  -H 'Content-Type: application/json' \
  -d '{"userId":1,"propertyId":1,"checkInDate":"2032-01-01","checkOutDate":"2032-01-03"}'

curl "http://localhost:8080/actuator/metrics/availability.cache.invalidations?tag=outcome:success"
```

✅ The booking returns `201`, and `success` goes up by 1.

### Test failures

Stop Redis, then create a booking and request availability:

```bash
docker stop booking-redis

curl -X POST http://localhost:8080/api/bookings \
  -H 'Content-Type: application/json' \
  -d '{"userId":1,"propertyId":1,"checkInDate":"2032-02-01","checkOutDate":"2032-02-03"}'

curl -w "\n%{time_total}s\n" "http://localhost:8080/api/properties/1/availability?checkIn=2029-05-10&checkOut=2029-05-12"
```

Then check the counters:

```bash
curl "http://localhost:8080/actuator/metrics/availability.cache.invalidations?tag=outcome:failure"
curl "http://localhost:8080/actuator/metrics/availability.cache.redis.errors?tag=operation:invalidate"
curl "http://localhost:8080/actuator/metrics/availability.cache.redis.errors?tag=operation:read"
curl "http://localhost:8080/actuator/metrics/availability.cache.redis.errors?tag=operation:lock"
```

✅ Expected:

- The booking still returns `201`: a Redis failure does not break bookings.
- `invalidations{outcome=failure}` = 1 and `redis.errors{operation=invalidate}` = 1.
- The availability request returns `200` from PostgreSQL, but takes about 5 s (see [Redis error metric](#redis-error-metric)).
- `read` goes up by about 50 and `lock` by 1.

### Clean up

```bash
docker start booking-redis
```

Stop the app with `Ctrl+C`. Bookings created during the test stay in the dev database.

## Kafka event publishing

Booking events are now published to Kafka. When a booking is created or cancelled, the event is first written to the PostgreSQL outbox table, in the same transaction as the booking. A scheduled publisher then reads the pending rows and sends each one to the Kafka topic `booking-events`. A row is marked as published only after Kafka acknowledges the message.

This is a learning milestone, not a move to microservices. The project is still a single Booking API; this step shows how the outbox links a database transaction to asynchronous event publishing.

```
Booking API → PostgreSQL outbox → scheduled publisher → Kafka topic booking-events
```

### How it works

- **One poll per second.** `OutboxKafkaPublisher` runs every second (`app.kafka.publisher.fixed-delay-ms`, default `1000`) and locks up to 20 unpublished rows, oldest first.
- **Locked rows are skipped by other instances.** The query uses `FOR UPDATE SKIP LOCKED`, so two running copies of the app never pick up the same rows.
- **Messages are keyed by booking ID.** All events for one booking go to the same partition, so they stay in order.
- **Kafka must acknowledge first.** The publisher waits up to 10 seconds for the broker (`acks=all`). Only then does it set `published_at` on the row.
- **A failure retries the whole batch.** If any send fails, the transaction rolls back and the rows stay unpublished, so the next poll sends them again.

### What I'm learning

- **Keyed messages:** how a Kafka producer publishes messages with a key to a topic.
- **Retries through the outbox:** how events that were not published stay in the table and are retried on the next poll.
- **Duplicate deliveries:** why delivery is *at least once*, and why consumers must handle duplicates safely. If Kafka acknowledges a message but the database transaction then rolls back, the row is still unpublished and the message is sent again. Each message carries a stable `eventId`, so a consumer can recognise one it has already processed.

### Message format

The message value is a JSON envelope around the outbox payload:

| Field           | Example                         |
| --------------- | ------------------------------- |
| `eventId`       | `27b1f769-…` (deduplication ID) |
| `aggregateType` | `Booking`                       |
| `aggregateId`   | `14` (also the message key)     |
| `eventType`     | `BookingCreated`                |
| `occurredAt`    | When the booking change happened |
| `payload`       | The booking data at that moment |

### Demo: create a booking and read its event

Start everything with Docker Compose:

```bash
docker compose up -d --build
```

#### 1. Start a consumer that waits for new messages

In one terminal:

```bash
docker exec -it booking-kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 \
  --topic booking-events \
  --property print.key=true
```

The consumer prints nothing at first. It waits for the next new message and prints every message from then on. Stop it with `Ctrl+C`.

Leave out `--from-beginning` and `--max-messages 1`. Together they print the *oldest* message on the topic and exit, so once the topic has any events you see an old one instead of your new booking's.

#### 2. Create a booking

In a second terminal, create a booking with `POST /api/bookings`. Pick dates that are free for the property, or the API returns `409 Conflict`:

```bash
curl -X POST http://localhost:8080/api/bookings \
  -H 'Content-Type: application/json' \
  -d '{"userId":1,"propertyId":1,"checkInDate":"2027-06-10","checkOutDate":"2027-06-12"}'
```

Response: `201 Created`

```json
{"id":15,"customerName":"Alice","propertyName":"London Apartment","checkInDate":"2027-06-10","checkOutDate":"2027-06-12","numberOfNights":2,"status":"PENDING"}
```

#### 3. Check for its `BookingCreated` event

Within about a second (one publisher poll), the consumer prints the event as the key (booking ID), a tab, then the JSON. Check that:

- `eventType` is `BookingCreated`
- the key, `aggregateId` and `payload.bookingId` are the new booking's `id`
- `payload.checkInDate` and `payload.checkOutDate` match the dates you sent

#### Verified example

The booking above was created as booking `15`. Its event on `booking-events`:

```
15	{"eventId":"47215519-b3f7-424e-8f64-32928a3c1bd4","aggregateType":"Booking","aggregateId":"15","eventType":"BookingCreated","occurredAt":"2026-11-30T03:19:28.819883Z","payload":{"status":"PENDING","userId":1,"bookingId":15,"propertyId":1,"checkInDate":"2027-06-10","checkOutDate":"2027-06-12","schemaVersion":1,"bookingVersion":0}}
```

| Field      | Booking created | Kafka event                  |
| ---------- | --------------- | ---------------------------- |
| Event type | New booking     | `BookingCreated` ✅          |
| Booking ID | `15`            | `bookingId: 15`, key `15` ✅ |
| Check-in   | `2027-06-10`    | `2027-06-10` ✅              |
| Check-out  | `2027-06-12`    | `2027-06-12` ✅              |

Event ID: `47215519-b3f7-424e-8f64-32928a3c1bd4`. The app log shows the same ID being published:

```bash
docker logs booking-api 2>&1 | grep "Published outbox"
```

```
c.example.service.OutboxKafkaPublisher : Published outbox event 47215519-b3f7-424e-8f64-32928a3c1bd4
```

### Tests run without Kafka

`application-test.properties` sets `app.kafka.enabled=false`. That turns off the publisher and the topic setup, so `./mvnw test` doesn't need a running broker.

## Frontend

`frontend/` contains a small React app (Vite) for working with bookings in the browser:

- Create a booking from a user ID, property ID and dates.
- List bookings, newest first, 10 per page, filtered by status.
- **Pay** for a `PENDING` booking. Payment is simulated in the browser (`simulatePayment` in `src/api.js`): it waits 1 second and succeeds 70% of the time. Success confirms the booking; failure cancels it, which frees its dates.
- Backend errors are shown using the `error` field of the response.

Run it with the API already running on port 8080:

```bash
cd frontend
npm install
npm run dev
```

Open the URL Vite prints (`http://localhost:5173` by default). The Vite dev server proxies `/api` to `http://localhost:8080`, so the browser stays on one origin and the backend needs no CORS configuration.

| Command | What it does |
|---|---|
| `npm run dev` | Development server with the `/api` proxy |
| `npm run build` | Production build into `frontend/dist` |
| `npm run preview` | Serves the production build locally |

The proxy exists only in the dev server: a production build served on its own needs the API on the same origin or CORS configured.

## Continuous integration

`.github/workflows/ci.yml` runs on every push to any branch and on pull requests to `main`:

| Job | What it does |
|---|---|
| `test` | Starts PostgreSQL 16 and Redis 7 as service containers, then runs `./mvnw -B clean verify` on Java 17 (Temurin) |
| `docker` | Builds the Docker image. Runs only after `test` passes |

- There is no `.env` in CI. The workflow sets `TEST_DB_URL`, `DB_USERNAME` and `DB_PASSWORD` itself, with throwaway credentials for a database that exists only for the job.
- In CI, PostgreSQL is on port `5432`; locally, Compose publishes it on `5433`.
- The workflow token is read-only (`permissions: contents: read`).

## Database migrations

Flyway applies the scripts in `src/main/resources/db/migration` at startup, and Hibernate only validates the schema (`ddl-auto=validate`).

| Version | File |
|---|---|
| V1 | `V1__create_initial_schema.sql` |
| V2 | `V2__finalize_booking_relationships.sql` |
| V3 | `V3__require_booking_status.sql` |
| V4 | `V4__add_booking_stay_dates.sql` |
| V5 | `V5__add_booking_availability_index.sql` |
| V6 | `V6__add_booking_version.sql` (the `@Version` column for optimistic locking) |
| V7 | `V7__create_outbox_event.sql` (the outbox table for Kafka publishing) |

See [db_migration.md](db_migration.md) for details.

## Further documentation

| File | Topic |
|---|---|
| [db_migration.md](db_migration.md) | Flyway setup and each migration |
| [database-optimisation.md](database-optimisation.md) | Index inspection and the availability index |
| [exceptions-handling.md](exceptions-handling.md) | Logging and the global exception handler |
| [booking-availability-and-concurrency.md](booking-availability-and-concurrency.md) | Overlap checks and concurrency control |
| [booking-availability-feature.md](booking-availability-feature.md) | Redis setup and the availability cache |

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
