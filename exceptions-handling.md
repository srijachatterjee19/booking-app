# Logging and Exception Handling

## 1. Overview

This work added structured logging for booking events and a catch-all exception handler, so that:

- Successful booking operations and expected rejections are traceable in the logs.
- Unexpected server errors are logged with their full stack trace.
- Clients never receive exception messages, stack traces, SQL or other internal details.
- Existing error responses (404, 409, 400) keep working exactly as before.

## 2. Logging audit (before the changes)

| Check                                               | Finding                                                                                                                                                                            |
| --------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `System.out` / `System.err` in application code     | None. Two `System.out.println` markers in `BookingControllerIntegrationTest` (SQL measurement for the N+1 investigation).                                                          |
| `spring.jpa.show-sql=true`                          | Enabled in the dev profile. Hibernate printed SQL straight to stdout, bypassing the logging system (no timestamp, level or thread, and cannot be filtered).                        |
| Logger in `BookingServiceImpl`                      | None. No `Logger`, `LoggerFactory` or `@Slf4j` anywhere in `src/main`.                                                                                                             |
| `GlobalExceptionHandler` logs unexpected exceptions | No. There was no catch-all handler, and none of the 8 handlers logged anything.                                                                                                    |
| Context logged for booking events                   | None for create, confirm, cancel or rejection.                                                                                                                                     |
| Stack traces logged for 500s, responses safe        | Yes, but only through Spring Boot defaults: Tomcat logged the stack trace, and Spring Boot's default error body omits the message and trace. Nothing in the project enforced this. |

## 3. SQL logging

Removed `spring.jpa.show-sql=true` from `application-dev.properties` and replaced it with Hibernate's SQL logger:

```properties
# SQL logging for local debugging only. Goes through the logging system
# (unlike show-sql, which prints straight to stdout); set to INFO to turn off.
logging.level.org.hibernate.SQL=DEBUG
spring.jpa.properties.hibernate.format_sql=true
```

SQL now goes through Spring Boot's logging infrastructure, with timestamps and levels, and can be switched off by changing one property. The test profile already used the same logger.

`spring.jpa.properties.hibernate.format_sql` is kept because it also formats the logger's output.

## 4. Business event logging

### Logger

`BookingServiceImpl` now has a class-level SLF4J logger:

```java
private static final Logger log = LoggerFactory.getLogger(BookingServiceImpl.class);
```

SLF4J is provided by Spring Boot's starters (with Logback underneath), so no extra dependency was needed.

### Events logged

| Event                                | Level      | Context                                       | Logged when                                                 |
| ------------------------------------ | ---------- | --------------------------------------------- | ----------------------------------------------------------- |
| Booking created                      | INFO       | booking ID, property ID, user ID              | After `save()` returns                                      |
| Booking confirmed                    | INFO       | booking ID                                    | After the status change is saved                            |
| Booking cancelled                    | INFO       | booking ID                                    | After the status change is saved                            |
| Booking rejected (overlapping dates) | INFO       | property ID, requested check-in and check-out | Immediately before `PropertyUnavailableException` is thrown |
| Invalid state transition             | Not logged | —                                             | Deferred; handled separately                                |

### Implementation

```java
if (overlapping) {
    log.info("Booking rejected: property {} unavailable from {} to {}",
            property.getId(), request.getCheckInDate(), request.getCheckOutDate());
    throw new PropertyUnavailableException(
            property.getId(), request.getCheckInDate(), request.getCheckOutDate());
}
...
Booking saved = bookingRepository.save(booking);

log.info("Booking {} created for property {} by user {}",
        saved.getId(), property.getId(), user.getId());
```

```java
booking.setStatus(BookingStatus.CONFIRMED);
Booking saved = bookingRepository.save(booking);

log.info("Booking {} confirmed", saved.getId());
```

### Rules followed

- **Parameterised logging:** all messages use `{}` placeholders, never string concatenation. The message is only built if the level is enabled.
- **No personal data:** only IDs and dates are logged. No customer names, email addresses or passwords.
- **Logged after success:** creation, confirmation and cancellation are logged only once the save has succeeded, so the logged booking ID is the real stored ID.

### Example output

From the concurrency integration test, where two threads attempt overlapping bookings:

```
[pool-3-thread-2] c.e.service.BookingServiceImpl : Booking 212 created for property 162 by user 172
[pool-3-thread-1] c.e.service.BookingServiceImpl : Booking rejected: property 162 unavailable from 2026-12-10 to 2026-12-15
```

The thread names show which request won the lock and which was rejected.

> **Note:** "logged after save" is not the same as "logged after commit". The transaction commits when the service method returns. If a commit ever failed after `save()`, the log would show a booking that was never stored. This is unlikely here, because the only write is that one insert or update.

## 5. Catch-all exception handler

### Requirements

1. Add a catch-all handler for `Exception.class`.
2. Log unexpected exceptions at ERROR.
3. Include the exception object in the logging call so the stack trace is retained.
4. Return HTTP 500.
5. Return a generic response such as `Internal Server Error`.
6. Never expose `ex.getMessage()`, stack traces, SQL errors or internal implementation details to the client.
7. Preserve the existing eight exception handlers.

### Implementation

Added to `GlobalExceptionHandler`, after the existing handlers:

```java
private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

@ExceptionHandler(Exception.class)
public ResponseEntity<Map<String, String>> handleUnexpected(Exception ex) {

        // Malformed JSON and bad parameter types don't carry a status
        if (ex instanceof HttpMessageNotReadableException
                        || ex instanceof TypeMismatchException) {
                return ResponseEntity
                                .badRequest()
                                .body(Map.of("error", "Bad Request"));
        }

        // Other Spring MVC client errors carry their own status
        if (ex instanceof ErrorResponse errorResponse
                        && errorResponse.getStatusCode().is4xxClientError()) {
                HttpStatusCode status = errorResponse.getStatusCode();
                HttpStatus resolved = HttpStatus.resolve(status.value());

                return ResponseEntity
                                .status(status)
                                .body(Map.of("error", resolved != null
                                                ? resolved.getReasonPhrase()
                                                : "Request error"));
        }

        // Passing the exception as the last argument keeps the stack trace.
        log.error("Unexpected error", ex);

        // Generic body only: never ex.getMessage(), stack traces or SQL.
        return ResponseEntity
                        .status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("error", "Internal Server Error"));
}
```

The eight existing handlers are unchanged. Spring picks the most specific matching handler, so `BookingNotFoundException`, `PropertyUnavailableException` and the others still go to their own handlers; only exceptions with no specific handler reach the catch-all.

### Why the catch-all handles Spring MVC client errors

A plain `@ExceptionHandler(Exception.class)` also catches Spring MVC's own exceptions, which were previously turned into the correct 4xx status by Spring's default resolver. The first version of the handler did not account for this: a test run showed malformed JSON and `?status=FOO` returning 500 and being logged at ERROR. The final version keeps every status unchanged:

| Request            | Before catch-all | after catch-all |
| ------------------ | ---------------- | --------------- |
| Malformed JSON     | 400              | 400             |
| `?status=FOO`      | 400              | 400             |
| Unknown URL        | 404              | 404             |
| Wrong HTTP method  | 405              | 405             |
| Wrong content type | 415              | 415             |

The fix has two parts:

- **Exceptions implementing `ErrorResponse`** (unknown URL, wrong method, unsupported media type, missing parameter, ...) carry their own status, which the handler reuses.
- **`HttpMessageNotReadableException` (malformed JSON) and `TypeMismatchException` (bad parameter types, e.g. `?status=FOO` or `/api/bookings/abc`)** do not implement `ErrorResponse`, so they are mapped to 400 explicitly.

These client errors are not logged at ERROR, which keeps ERROR reserved for real server failures.

### Response format change

Spring framework errors previously returned Spring Boot's default body (`timestamp`, `status`, `error`, `path`). They now return `{"error": "..."}`, the same shape as the rest of the API.

## 6. Verifying a real 500

No endpoint fails on demand, so a temporary test was used to force an unexpected exception. A throwaway controller threw an exception whose message imitated leaked SQL:

```java
throw new IllegalStateException("SELECT * FROM users WHERE password='hunter2'");
```

The test used a standalone `MockMvc` with the real `GlobalExceptionHandler`:

| Check                           | Result                                                                                                         |
| ------------------------------- | -------------------------------------------------------------------------------------------------------------- |
| HTTP status                     | 500                                                                                                            |
| Response body                   | `{"error":"Internal Server Error"}`                                                                            |
| SQL or password in the response | No                                                                                                             |
| Log                             | `ERROR ... GlobalExceptionHandler -- Unexpected error`, followed by the exception message and full stack trace |

The temporary test was deleted after the check.

## 7. Verifying exception behaviour

Each scenario was sent as a real HTTP request to the running application, connected to `booking_test_db`. A dedicated test user and property were created for the run and deleted afterwards (0 rows left), so the integration tests are not affected.

| Scenario                     | Request                                                              | Expected | Actual  | Response body                                                                                                        |
| ---------------------------- | -------------------------------------------------------------------- | -------- | ------- | -------------------------------------------------------------------------------------------------------------------- |
| Nonexistent booking ID       | `GET /api/bookings/99999999`                                         | 404      | **404** | `{"error":"Booking not found with id: 99999999"}`                                                                    |
| Invalid state transition     | `POST /api/bookings/269/confirm` (a cancelled booking)               | 409      | **409** | `{"error":"Only pending bookings can be confirmed"}`                                                                 |
| Overlapping dates            | `POST /api/bookings` for 12–17 Mar, over an active 10–15 Mar booking | 409      | **409** | `{"error":"Property 195 is not available from 2027-03-12 to 2027-03-17"}`                                            |
| Invalid sort field           | `GET /api/bookings?sort=user.email`                                  | 400      | **400** | `{"error":"Invalid sort field 'user.email'. Allowed fields: checkInDate, checkOutDate, id, numberOfNights, status"}` |
| Malformed JSON               | `POST /api/bookings` with body `{"userId": 1,`                       | 400      | **400** | `{"error":"Bad Request"}`                                                                                            |
| Invalid enum query parameter | `GET /api/bookings?status=FOO`                                       | 400      | **400** | `{"error":"Bad Request"}`                                                                                            |
| Unsupported HTTP method      | `DELETE /api/bookings`                                               | 405      | **405** | `{"error":"Method Not Allowed"}`                                                                                     |
| Unexpected server exception  | `GET /api/bookings?page=2147483647&size=50`                          | 500      | **500** | `{"error":"Internal Server Error"}`                                                                                  |

### Logs during the run

The unexpected exception was logged once at ERROR, with its cause and stack trace, while the response stayed generic:

```
ERROR ... c.e.exceptions.GlobalExceptionHandler : Unexpected error
org.springframework.dao.InvalidDataAccessApiUsageException: Page offset exceeds Integer.MAX_VALUE (2147483647)
    at org.springframework.data.jpa.support.PageableUtils.getOffsetAsInteger(PageableUtils.java:42)
```

None of the other seven scenarios produced an ERROR log line.

The booking events from the setup and the overlap scenario were logged at INFO with IDs only:

```
Booking 268 created for property 195 by user 205
Booking 269 created for property 195 by user 205
Booking 269 cancelled
Booking rejected: property 195 unavailable from 2027-03-12 to 2027-03-17
```

### Result

**PASS:** all eight scenarios returned the expected status, and all 23 automated tests pass.

## 8. Observations and possible improvements

- **Huge page numbers return 500.** `page=2147483647` overflows Spring Data's integer page offset. It was useful as a real unexpected exception for this check, but it is really invalid client input and should arguably be rejected with 400, alongside the existing sort validation.
- **No permanent test for the 500 path.** The generic 500 response was verified with a temporary test. A permanent test would protect it from future changes, for example someone adding a handler that returns `ex.getMessage()`.
- **Test SQL markers.** The two `System.out.println` markers in `BookingControllerIntegrationTest.shouldListBookings()` were added for the N+1 measurement and can be removed.

## 9. Engineering Concepts Practised

- SLF4J logging through Spring Boot's logging infrastructure
- Choosing log levels (INFO for business events, ERROR for unexpected failures)
- Parameterised logging
- Keeping personal data out of logs
- Global exception handling with `@RestControllerAdvice`
- Exception handler precedence (specific handlers before the catch-all)
- Spring MVC's `ErrorResponse` and framework exception types
- Preserving stack traces in logs while keeping error responses generic
- Verifying error behaviour end to end against a running application
