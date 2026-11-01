
package com.example.exceptions;

import com.example.web.InvalidSortFieldException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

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

                return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(Map.of("error", ex.getMessage()));
        }

        @ExceptionHandler(PropertyUnavailableException.class)
        public ResponseEntity<Map<String, String>> handlePropertyUnavailable(
                        PropertyUnavailableException ex) {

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
}
