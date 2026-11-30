# Kafka event publishing

The Booking API publishes booking events to Kafka. For how the publisher works, see [Kafka event publishing](README.md#kafka-event-publishing) in the README.

## The flow

```
Booking API → PostgreSQL outbox → scheduled publisher → booking-events
```

1. **Booking API:** a booking is created or cancelled.
2. **PostgreSQL outbox:** the event is written to the `outbox_event` table, in the same transaction as the booking.
3. **Scheduled publisher:** every second, `OutboxKafkaPublisher` reads the unpublished rows, sends each one to Kafka, and sets `published_at` once Kafka acknowledges it.
4. **`booking-events`:** the Kafka topic. Each message is keyed by booking ID.

## Step 1: Verify publishing

The goal is to create a booking and confirm that its `BookingCreated` event reaches Kafka.

### Prerequisites

The app and Kafka are running in Docker Compose:

```bash
docker compose up -d --build
docker ps --filter name=booking-api --filter name=booking-kafka
```

### 1. Start a consumer that waits for new messages

In one terminal:

```bash
docker exec -it booking-kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 \
  --topic booking-events \
  --property print.key=true
```

The consumer prints nothing at first: it waits for the next new message and prints every message from then on. Stop it with `Ctrl+C`.

Don't use `--from-beginning` with `--max-messages 1`. That combination prints the *oldest* message on the topic and exits, so once the topic has any events you see an old one instead of your new booking's.

### 2. Create a booking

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

### 3. Check for its `BookingCreated` event

Within about a second (one publisher poll), the consumer prints the event: the key (booking ID), a tab, then the JSON. Check that:

- `eventType` is `BookingCreated`
- the key, `aggregateId` and `payload.bookingId` are the new booking's `id`
- `payload.checkInDate` and `payload.checkOutDate` match the dates you sent

### Verified example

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

Event ID: `47215519-b3f7-424e-8f64-32928a3c1bd4`. The Booking API log shows the same ID being published, with no errors:

```bash
docker logs booking-api 2>&1 | grep "Published outbox"
```

```
c.example.service.OutboxKafkaPublisher : Published outbox event 47215519-b3f7-424e-8f64-32928a3c1bd4
```

✅ Publishing works.

### If the consumer prints nothing

Check the Booking API log:

```bash
docker logs booking-api 2>&1 | grep -E "Published outbox|Could not publish|ERROR"
```

| What the log shows                    | Meaning                                                                                   |
| ------------------------------------- | ----------------------------------------------------------------------------------------- |
| `Published outbox event <id>`         | The event reached Kafka. Check the consumer was started *before* the booking was created |
| `Could not publish outbox event <id>` | Kafka rejected the send or timed out; the row stays unpublished and is retried next poll |
| Neither                               | The publisher isn't running, or no outbox row was written for the booking                 |

### Things to know

- **Console-consumer warnings are harmless.** The `[error][cds]` lines come from Kafka's Java runtime at startup, and the `KIP-848` line is an informational notice.
- **Test bookings stay in the dev database.** Bookings 14 and 15 were created while testing this step.
