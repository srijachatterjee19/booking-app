
package com.example.controller;

import com.example.service.BookingService;
import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.enums.BookingStatus;
import com.example.web.SortValidator;

import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.SortDefault;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", "checkInDate", "checkOutDate", "numberOfNights", "status");

    private final BookingService bookingService;
    private final SortValidator sortValidator;

    public BookingController(BookingService bookingService, SortValidator sortValidator) {
        this.bookingService = bookingService;
        this.sortValidator = sortValidator;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookingResponse createBooking(@Valid @RequestBody CreateBookingRequest request) {
        return bookingService.createBooking(request);
    }

    @GetMapping("/{id}")
    public BookingResponse getBookingById(@PathVariable Long id) {
        return bookingService.getBookingById(id);
    }

    @PatchMapping("/{id}/cancel")
    public BookingResponse cancelBooking(@PathVariable Long id) {
        return bookingService.cancelBooking(id);
    }

    @GetMapping
    public Page<BookingResponse> getAllBookings(
            @RequestParam(required = false) BookingStatus status,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Long propertyId,
            // Used only when the request has no sort parameter, so offset
            // pagination always has a deterministic order.
            @SortDefault(sort = "id", direction = Sort.Direction.ASC) Pageable pageable) {

        sortValidator.validate(pageable, ALLOWED_SORT_FIELDS);

        return bookingService.searchBookings(
                status, userId, propertyId, pageable);
    }

    @PostMapping("/{id}/confirm")
    public BookingResponse confirmBooking(@PathVariable Long id) {
        return bookingService.confirmBooking(id);
    }
}
