package com.example.repository;

import java.time.LocalDate;

public interface BookingDateRange {
    LocalDate getCheckInDate();

    LocalDate getCheckOutDate();
}
