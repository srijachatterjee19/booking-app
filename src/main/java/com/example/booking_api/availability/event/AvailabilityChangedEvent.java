package com.example.booking_api.availability.event;

import java.time.LocalDate;

public record AvailabilityChangedEvent(
                Long propertyId,
                LocalDate checkInDate,
                LocalDate checkOutDate) {
}
