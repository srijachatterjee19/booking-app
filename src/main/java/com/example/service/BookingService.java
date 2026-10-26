
package com.example.service;

import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.enums.BookingStatus;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface BookingService {

    BookingResponse createBooking(CreateBookingRequest request);

    BookingResponse getBookingById(Long id);

    Page<BookingResponse> getAllBookings(Pageable pageable);

    Page<BookingResponse> searchBookings(
            BookingStatus status,
            Long userId,
            Long propertyId,
            Pageable pageable);

    BookingResponse confirmBooking(Long id);

    BookingResponse cancelBooking(Long id);
}
