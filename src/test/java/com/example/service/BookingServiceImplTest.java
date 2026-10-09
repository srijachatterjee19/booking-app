package com.example.service;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import com.example.exceptions.BookingNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BookingServiceImplTest {

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        bookingService = new BookingServiceImpl();
    }

    @Test
    void shouldCreateBookingWithPendingStatus() {
        Booking booking = new Booking(
                null,
                "Alice",
                "London Apartment",
                3,
                null);

        Booking created = bookingService.createBooking(booking);

        assertEquals(1L, created.getId());
        assertEquals(BookingStatus.PENDING, created.getStatus());
    }

    @Test
    void shouldRetrieveExistingBooking() {
        Booking created = bookingService.createBooking(new Booking(
                null,
                "Alice",
                "London Apartment",
                3,
                null));

        Booking retrieved = bookingService.getBookingById(created.getId());

        assertNotNull(retrieved);
        assertEquals("Alice", retrieved.getCustomerName());
    }

    @Test
    void shouldThrowExceptionWhenBookingDoesNotExist() {
        BookingNotFoundException exception = assertThrows(
                BookingNotFoundException.class,
                () -> bookingService.getBookingById(999L));

        assertEquals(
                "Booking not found with ID: 999",
                exception.getMessage());
    }

    @Test
    void shouldCancelBooking() {
        Booking booking = new Booking(
                null,
                "Alice",
                "London Apartment",
                3,
                null);

        Booking created = bookingService.createBooking(booking);

        bookingService.cancelBooking(created.getId());

        Booking cancelled = bookingService.getBookingById(created.getId());

        assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
    }

    @Test
    void shouldReturnAllBookings() {
        bookingService.createBooking(new Booking(
                null,
                "Alice",
                "London Apartment",
                3,
                null));
        bookingService.createBooking(new Booking(
                null,
                "Bob",
                "Paris Studio",
                2,
                null));

        List<Booking> bookings = bookingService.getAllBookings();

        assertEquals(2, bookings.size());
    }
}
