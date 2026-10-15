# Booking API

A Spring Boot REST API for creating and managing property bookings. Bookings are stored in memory, so they are lost when the server restarts.

## Running the server

```bash
./mvnw spring-boot:run
```

The API is served at `http://localhost:8080/api/bookings`.

## Examples

### Create a booking

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{
    "customerName": "Alice",
    "propertyName": "London Apartment",
    "numberOfNights": 3
  }'
```

Response: `201 Created`

```json
{"id":1,"customerName":"Alice","propertyName":"London Apartment","numberOfNights":3,"status":"PENDING"}
```

The server assigns the `id`, and every new booking starts with status `PENDING`.

### Invalid booking: zero nights

`numberOfNights` must be at least 1.

```bash
curl -i -X POST http://localhost:8080/api/bookings \
  -H "Content-Type: application/json" \
  -d '{
    "customerName": "Alice",
    "propertyName": "London Apartment",
    "numberOfNights": 0
  }'
```

Response: `400 Bad Request`

```json
{"error":"numberOfNights: numberOfNights must be at least 1"}
```

### Booking that does not exist

```bash
curl -i http://localhost:8080/api/bookings/999
```

Response: `404 Not Found`

```json
{"error":"Booking not found with id: 999"}
```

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
