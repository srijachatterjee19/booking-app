package com.example.exceptions;

import java.time.LocalDate;

public class PropertyUnavailableException extends RuntimeException {

    public PropertyUnavailableException(Long propertyId, LocalDate checkInDate, LocalDate checkOutDate) {
        super("Property " + propertyId + " is not available from "
                + checkInDate + " to " + checkOutDate);
    }
}
