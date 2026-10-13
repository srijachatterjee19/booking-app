package com.example.service;

import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;

import java.util.List;

public interface BookingService {

    BookingResponse createBooking(CreateBookingRequest request);

    BookingResponse getBookingById(Long id);

    List<BookingResponse> getAllBookings();

    BookingResponse cancelBooking(Long id);
}
