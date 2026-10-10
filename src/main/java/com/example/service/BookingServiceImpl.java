package com.example.service;

import org.springframework.stereotype.Service;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import com.example.exceptions.BookingNotFoundException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class BookingServiceImpl implements BookingService {

    private final Map<Long, Booking> bookings;
    private Long nextId = 1L;

    public BookingServiceImpl() {
        this.bookings = new HashMap<>();
    }

    @Override
    public Booking createBooking(Booking booking) {
        booking.setId(nextId++);
        booking.setStatus(BookingStatus.PENDING);
        bookings.put(booking.getId(), booking);
        return booking;
    }

    @Override
    public Booking getBookingById(Long id) {
        Booking booking = bookings.get(id);
        if (booking == null) {
            throw new BookingNotFoundException(id);
        }
        return booking;
    }

    @Override
    public List<Booking> getAllBookings() {
        return new ArrayList<>(bookings.values());
    }

    @Override
    public void cancelBooking(Long id) {
        Booking booking = getBookingById(id);
        booking.setStatus(BookingStatus.CANCELLED);
    }
}