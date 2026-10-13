package com.example.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import com.example.exceptions.BookingNotFoundException;
import com.example.repository.BookingRepository;

@Service
public class BookingServiceImpl implements BookingService {

    private final BookingRepository bookingRepository;

    public BookingServiceImpl(BookingRepository bookingRepository) {
        this.bookingRepository = bookingRepository;
    }

    @Override
    public BookingResponse createBooking(CreateBookingRequest request) {
        Booking booking = new Booking();
        booking.setCustomerName(request.getCustomerName());
        booking.setPropertyName(request.getPropertyName());
        booking.setNumberOfNights(request.getNumberOfNights());
        booking.setStatus(BookingStatus.PENDING);
        return toResponse(bookingRepository.save(booking));
    }

    @Override
    public BookingResponse getBookingById(Long id) {
        return toResponse(findBooking(id));
    }

    @Override
    public Page<BookingResponse> getAllBookings(Pageable pageable) {
        return bookingRepository.findAll(pageable)
                .map(this::toResponse);
    }

    @Override
    public BookingResponse cancelBooking(Long id) {
        Booking booking = findBooking(id);
        booking.setStatus(BookingStatus.CANCELLED);
        return toResponse(bookingRepository.save(booking));
    }

    private Booking findBooking(Long id) {
        return bookingRepository.findById(id)
                .orElseThrow(() -> new BookingNotFoundException(id));
    }

    private BookingResponse toResponse(Booking booking) {
        return new BookingResponse(
                booking.getId(),
                booking.getCustomerName(),
                booking.getPropertyName(),
                booking.getNumberOfNights(),
                booking.getStatus());
    }
}
