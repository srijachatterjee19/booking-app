# Database Migrations

The database schema is managed by [Flyway](https://documentation.red-gate.com/flyway). Flyway runs automatically when the application starts, before Hibernate, and applies any migration scripts that have not been applied yet.

## Setup

**Dependencies** (`pom.xml`):

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-flyway</artifactId>
</dependency>

<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-database-postgresql</artifactId>
</dependency>
```

On Spring Boot 4, use `spring-boot-starter-flyway` rather than `flyway-core` alone. Flyway's auto-configuration lives in a separate Spring Boot module, and without it Flyway is on the classpath but never runs.

**Configuration** (`src/main/resources/application.properties`):

```properties
spring.jpa.hibernate.ddl-auto=validate

spring.flyway.enabled=true
spring.flyway.baseline-on-migrate=true
spring.flyway.baseline-version=1
```

- Flyway connects using the existing `spring.datasource.*` settings.
- Migration scripts are read from `src/main/resources/db/migration` (Flyway's default location).
- `ddl-auto=validate` means Hibernate no longer creates or alters tables. It only checks that the schema Flyway built matches the JPA entities, and startup fails if they differ.

## Migrations

| Version | File | What it does |
|---|---|---|
| V1 | `V1__create_initial_schema.sql` | Creates `users`, `properties` and the original `booking` table |
| V2 | `V2__finalize_booking_relationships.sql` | Links each booking to a user and a property, and removes the old name columns |

### V1: create the initial schema

Recreates the schema that Hibernate originally generated:

- **`users`**: `id`, `email` (unique), `name`
- **`properties`**: `id`, `location`, `name`, `nightly_rate` (`NUMERIC(10, 2)`)
- **`booking`**: `id`, `customer_name`, `property_name`, `number_of_nights`, `status`, plus nullable `user_id` and `property_id` columns
  - `number_of_nights` must be at least 1
  - `status` must be `PENDING`, `CONFIRMED` or `CANCELLED`

### V2: finalize booking relationships

1. Makes `user_id` and `property_id` `NOT NULL`, so every booking must have a user and a property.
2. Adds foreign keys `fk_booking_user` (to `users.id`) and `fk_booking_property` (to `properties.id`).
3. Drops `customer_name` and `property_name`. These values now come from the linked user and property.

## How the baseline works

`baseline-on-migrate=true` with `baseline-version=1` decides what happens on the first run:

| Database state | What Flyway does |
|---|---|
| **Empty** (new database) | Runs V1, then V2 |
| **Existing tables, no Flyway history** (created earlier by Hibernate) | Records a baseline at version 1 without running V1, then runs V2 |
| **Has Flyway history** | Runs only migrations newer than the last one applied |

The baseline lets Flyway adopt a database that Hibernate created before Flyway was added. V1 describes that existing schema, so it doesn't need to run there.

### Before running V2 on an existing database

V2 fails if any existing booking has no `user_id` or `property_id`, because PostgreSQL can't add `NOT NULL` to a column that contains nulls. Fix those rows first, either by linking them to a real user and property or by deleting them:

```sql
DELETE FROM booking WHERE user_id IS NULL OR property_id IS NULL;
```

## Running the migrations

Start PostgreSQL:

```bash
docker compose up -d
```

Start the application. Flyway applies pending migrations on startup:

```bash
./mvnw spring-boot:run
```

To run against a different database, such as a separate test database, override the URL. The port must match the one PostgreSQL is exposed on:

```bash
./mvnw spring-boot:run \
  -Dspring-boot.run.arguments="--spring.datasource.url=jdbc:postgresql://localhost:5433/booking_test_db --server.port=8081"
```

Check which migrations have been applied:

```bash
docker exec booking-postgres psql -U booking_user -d booking_db \
  -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;"
```

## Adding a new migration

1. Create a file in `src/main/resources/db/migration` named `V<next number>__<description>.sql`, for example `V3__add_booking_dates.sql`. Use two underscores after the version number.
2. Update the matching JPA entity, so that `ddl-auto=validate` passes.
3. Restart the application.

Never edit a migration that has already been applied. Flyway stores a checksum of every applied script and fails at startup if one changes. Make every change in a new migration instead.
