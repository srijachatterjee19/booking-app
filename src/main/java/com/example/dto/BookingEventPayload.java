package com.example.dto;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;

import java.time.LocalDate;

// Body of booking outbox events. Bump SCHEMA_VERSION when the shape changes
// so consumers can tell old and new payloads apart.
public record BookingEventPayload(
        int schemaVersion,
        Long bookingId,
        Long userId,
        Long propertyId,
        LocalDate checkInDate,
        LocalDate checkOutDate,
        BookingStatus status,
        Long bookingVersion) {

    public static final int SCHEMA_VERSION = 1;

    public static BookingEventPayload from(Booking booking) {
        return new BookingEventPayload(
                SCHEMA_VERSION,
                booking.getId(),
                booking.getUser().getId(),
                booking.getProperty().getId(),
                booking.getCheckInDate(),
                booking.getCheckOutDate(),
                booking.getStatus(),
                booking.getVersion());
    }
}
