package com.example.service;

import com.example.entities.Booking;

import java.util.List;

public interface BookingService {

    Booking createBooking(Booking booking);

    Booking getBookingById(Long id);

    List<Booking> getAllBookings();

    void cancelBooking(Long id);
}
