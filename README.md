# Booking API

A Spring Boot REST API for managing property bookings. The project is a single API application.

## Features

- Create, view, confirm, and cancel bookings.
- Prevent overlapping active bookings and handle concurrent updates.
- Cache property availability in Redis.
- Write booking events to a PostgreSQL outbox and publish them to Kafka using Debezium CDC.
- Expose application and cache metrics through Prometheus and Grafana.
- Includes a small React frontend.

## Tech stack

Java 17 · Spring Boot · PostgreSQL · Flyway · Redis · Kafka · Debezium · Prometheus · Grafana · React

## Start the application

1. Create your local environment file and set the database credentials:

   ```bash
   cp .env.example .env
   ```

2. Start the Compose stack:

   ```bash
   docker compose up --build -d
   ```

The API is available at `http://localhost:8080`.

| Tool               | URL                                         |
| ------------------ | ------------------------------------------- |
| Booking API        | `http://localhost:8080/api/bookings`        |
| Health             | `http://localhost:8080/actuator/health`     |
| Prometheus metrics | `http://localhost:8080/actuator/prometheus` |
| Prometheus         | `http://localhost:9090`                     |
| Grafana            | `http://localhost:3000`                     |

Stop the stack with `docker compose down`. This preserves the local data volumes.

## Run tests

```bash
./mvnw test
```
