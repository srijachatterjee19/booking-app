
package com.example.booking_api.availability;

import com.example.booking_api.availability.cache.AvailabilityCacheService;
import com.example.enums.BookingStatus;
import com.example.repository.BookingDateRange;
import com.example.repository.BookingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

@Service
public class AvailabilityService {

    private static final List<BookingStatus> ACTIVE_STATUSES = List.of(BookingStatus.PENDING, BookingStatus.CONFIRMED);

    private final BookingRepository bookingRepository;
    private final AvailabilityCacheService cacheService;

    public AvailabilityService(
            BookingRepository bookingRepository,
            AvailabilityCacheService cacheService) {
        this.bookingRepository = bookingRepository;
        this.cacheService = cacheService;
    }

    @Transactional(readOnly = true)
    public Set<LocalDate> getUnavailableDates(Long propertyId, YearMonth month) {

        var cachedDates = cacheService.getUnavailableDates(propertyId, month);

        if (cachedDates.isPresent()) {
            return cachedDates.get();
        }

        // Capture the generation before querying PostgreSQL.
        String generation = cacheService
                .getGeneration(propertyId, month)
                .orElse(null);

        LocalDate monthStart = month.atDay(1);
        LocalDate monthEnd = month.plusMonths(1).atDay(1);

        Collection<BookingDateRange> bookingRanges =
                bookingRepository.findBookingDateRangesForAvailability(
                        propertyId,
                        monthStart,
                        monthEnd,
                        ACTIVE_STATUSES
                );

        Set<LocalDate> unavailableDates = new TreeSet<>();

        for (BookingDateRange booking : bookingRanges) {
            LocalDate start = booking.getCheckInDate().isBefore(monthStart)
                    ? monthStart : booking.getCheckInDate();

            LocalDate end = booking.getCheckOutDate().isAfter(monthEnd)
                    ? monthEnd : booking.getCheckOutDate();

            for (LocalDate date = start;
                 date.isBefore(end);
                 date = date.plusDays(1)) {

                unavailableDates.add(date);
            }
        }

        // Don't cache if Redis was unavailable when we read the generation.
        if (generation != null) {
            cacheService.cacheUnavailableDates(
                    propertyId, month, unavailableDates, generation
            );
        }

        return unavailableDates;
    }

    public Set<LocalDate> getUnavailableDates(
            Long propertyId,
            LocalDate checkIn,
            LocalDate checkOut) {

        if (checkIn == null || checkOut == null || !checkOut.isAfter(checkIn)) {
            throw new IllegalArgumentException(
                    "Check-out date must be after check-in date"
            );
        }

        Set<LocalDate> unavailableDates = new TreeSet<>();

        YearMonth currentMonth = YearMonth.from(checkIn);
        YearMonth lastMonth = YearMonth.from(checkOut.minusDays(1));

        while (!currentMonth.isAfter(lastMonth)) {

            Set<LocalDate> monthlyUnavailableDates =
                    getUnavailableDates(propertyId, currentMonth);

            unavailableDates.addAll(monthlyUnavailableDates);

            currentMonth = currentMonth.plusMonths(1);
        }

        // Return only dates inside the requested stay.
        return unavailableDates.stream()
                .filter(date -> !date.isBefore(checkIn))
                .filter(date -> date.isBefore(checkOut))
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
    }
}
