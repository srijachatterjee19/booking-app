package com.example.booking_api.availability;

import java.time.LocalDate;
import java.util.Set;

public record AvailabilityResponse(
                Long propertyId,
                LocalDate checkInDate,
                LocalDate checkOutDate,
                boolean available,
                Set<LocalDate> unavailableDates) {
}
