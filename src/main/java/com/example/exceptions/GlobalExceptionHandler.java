
package com.example.exceptions;

import com.example.monitoring.BookingMetrics;
import com.example.web.InvalidSortFieldException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

        private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

        private final BookingMetrics bookingMetrics;

        public GlobalExceptionHandler(BookingMetrics bookingMetrics) {
                this.bookingMetrics = bookingMetrics;
        }

        @ExceptionHandler(BookingNotFoundException.class)
        public ResponseEntity<Map<String, String>> handleBookingNotFound(
                        BookingNotFoundException exception) {

                return ResponseEntity
                                .status(HttpStatus.NOT_FOUND)
                                .body(Map.of("error", exception.getMessage()));
        }

        @ExceptionHandler({
                        UserNotFoundException.class,
                        PropertyNotFoundException.class
        })
        public ResponseEntity<Map<String, String>> handleRelatedEntityNotFound(
                        RuntimeException exception) {

                return ResponseEntity
                                .status(HttpStatus.NOT_FOUND)
                                .body(Map.of("error", exception.getMessage()));
        }

        @ExceptionHandler(MethodArgumentNotValidException.class)
        public ResponseEntity<Map<String, String>> handleValidationErrors(
                        MethodArgumentNotValidException exception) {

                String errors = exception.getBindingResult()
                                .getFieldErrors()
                                .stream()
                                .map(error -> error.getField() + ": "
                                                + error.getDefaultMessage())
                                .collect(Collectors.joining(", "));

                return ResponseEntity
                                .badRequest()
                                .body(Map.of("error", errors));
        }

        @ExceptionHandler(InvalidBookingStateException.class)
        public ResponseEntity<Map<String, String>> handleInvalidBookingState(
                        InvalidBookingStateException ex) {

                bookingMetrics.rejectedInvalidState();

                return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(Map.of("error", ex.getMessage()));
        }

        @ExceptionHandler(PropertyUnavailableException.class)
        public ResponseEntity<Map<String, String>> handlePropertyUnavailable(
                        PropertyUnavailableException ex) {

                bookingMetrics.rejectedUnavailable();

                return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(Map.of("error", ex.getMessage()));
        }

        @ExceptionHandler(InvalidSortFieldException.class)
        public ResponseEntity<Map<String, String>> handleInvalidSortField(
                        InvalidSortFieldException ex) {

                return ResponseEntity
                                .badRequest()
                                .body(Map.of("error", ex.getMessage()));
        }

        // Defensive fallback only: SortValidator should reject bad sort fields
        // before the repository runs. This keeps anything it misses from
        // surfacing as a 500.
        @ExceptionHandler(PropertyReferenceException.class)
        public ResponseEntity<Map<String, String>> handlePropertyReference(
                        PropertyReferenceException ex) {

                return ResponseEntity
                                .badRequest()
                                .body(Map.of("error", "Invalid sort field '"
                                                + ex.getPropertyName() + "'"));
        }

        // Optimistic locking conflict (@Version): another request changed the
        // same booking between this request's read and its write. Expected
        // under concurrency, so 409 rather than 500, and a WARN without a stack
        // trace. The exception message is not returned: it names internal classes.
        @ExceptionHandler(OptimisticLockingFailureException.class)
        public ResponseEntity<Map<String, String>> handleOptimisticLockingFailure(
                        OptimisticLockingFailureException ex) {

                log.warn("Concurrent modification rejected: {}", ex.getMessage());
                bookingMetrics.rejectedConcurrentModification();

                return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(Map.of("error", "The booking was modified by another request. "
                                                + "Reload it and try again."));
        }

        // Catch-all for anything the handlers above don't cover.
        @ExceptionHandler(Exception.class)
        public ResponseEntity<Map<String, String>> handleUnexpected(Exception ex) {

                // Spring MVC's own client errors keep their 4xx status rather
                // than being turned into 500s. Malformed JSON and bad parameter
                // types (e.g. ?status=FOO) don't carry a status, so map them here.
                if (ex instanceof HttpMessageNotReadableException
                                || ex instanceof TypeMismatchException) {
                        return ResponseEntity
                                        .badRequest()
                                        .body(Map.of("error", "Bad Request"));
                }

                // Others (unknown URL, wrong method, unsupported media type, ...)
                // implement ErrorResponse and carry their own status.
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
}
