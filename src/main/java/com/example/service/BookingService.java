package com.example.service;

import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface BookingService {

    BookingResponse createBooking(CreateBookingRequest request);

    BookingResponse getBookingById(Long id);

    Page<BookingResponse> getAllBookings(Pageable pageable);

    BookingResponse cancelBooking(Long id);
}
