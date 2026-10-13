package com.example.service;

import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import com.example.exceptions.BookingNotFoundException;
import com.example.repository.BookingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookingServiceImplTest {

    @Mock
    private BookingRepository bookingRepository;

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        bookingService = new BookingServiceImpl(bookingRepository);
    }

    @Test
    void shouldCreateBookingWithPendingStatus() {
        CreateBookingRequest request = new CreateBookingRequest(
                "Alice",
                "London Apartment",
                3);

        // The database assigns the ID on save, so the mock does the same
        when(bookingRepository.save(any(Booking.class))).thenAnswer(invocation -> {
            Booking saved = invocation.getArgument(0);
            saved.setId(1L);
            return saved;
        });

        BookingResponse created = bookingService.createBooking(request);

        assertEquals(1L, created.getId());
        assertEquals(BookingStatus.PENDING, created.getStatus());
    }

    @Test
    void shouldRetrieveExistingBooking() {
        Booking booking = new Booking(
                1L,
                "Alice",
                "London Apartment",
                3,
                BookingStatus.PENDING);
        when(bookingRepository.findById(1L)).thenReturn(Optional.of(booking));

        BookingResponse retrieved = bookingService.getBookingById(1L);

        assertNotNull(retrieved);
        assertEquals("Alice", retrieved.getCustomerName());
    }

    @Test
    void shouldThrowExceptionWhenBookingDoesNotExist() {
        when(bookingRepository.findById(999L)).thenReturn(Optional.empty());

        BookingNotFoundException exception = assertThrows(
                BookingNotFoundException.class,
                () -> bookingService.getBookingById(999L));

        assertEquals(
                "Booking not found with id: 999",
                exception.getMessage());
    }

    @Test
    void shouldCancelBooking() {
        Booking booking = new Booking(
                1L,
                "Alice",
                "London Apartment",
                3,
                BookingStatus.PENDING);
        when(bookingRepository.findById(1L)).thenReturn(Optional.of(booking));
        when(bookingRepository.save(booking)).thenReturn(booking);

        BookingResponse cancelled = bookingService.cancelBooking(1L);

        assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
        verify(bookingRepository).save(booking);
    }

    @Test
    void shouldReturnAllBookings() {
        Pageable pageable = PageRequest.of(0, 10);
        when(bookingRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(
                new Booking(1L, "Alice", "London Apartment", 3, BookingStatus.PENDING),
                new Booking(2L, "Bob", "Paris Studio", 2, BookingStatus.PENDING))));

        Page<BookingResponse> bookings = bookingService.getAllBookings(pageable);

        assertEquals(2, bookings.getContent().size());
    }
}
