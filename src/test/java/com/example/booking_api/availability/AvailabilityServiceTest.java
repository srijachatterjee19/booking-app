package com.example.booking_api.availability;

import com.example.booking_api.availability.cache.AvailabilityCacheService;
import com.example.enums.BookingStatus;
import com.example.repository.BookingDateRange;
import com.example.repository.BookingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AvailabilityServiceTest {

        private BookingRepository bookingRepository;
        private AvailabilityCacheService cacheService;
        private AvailabilityService availabilityService;

        private final Long propertyId = 101L;
        private final YearMonth month = YearMonth.of(2026, 12);

        @BeforeEach
        void setUp() {
                bookingRepository = mock(BookingRepository.class);
                cacheService = mock(AvailabilityCacheService.class);

                availabilityService = new AvailabilityService(
                                bookingRepository,
                                cacheService);

                when(cacheService.getGeneration(anyLong(), any()))
                                .thenReturn(Optional.of("0"));
        }

        @Test
        void shouldReturnCachedDatesWithoutQueryingDatabase() {

                Set<LocalDate> cachedDates = Set.of(
                                LocalDate.of(2026, 12, 10),
                                LocalDate.of(2026, 12, 11));

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.of(cachedDates));

                Set<LocalDate> result = availabilityService.getUnavailableDates(propertyId, month);

                assertThat(result).containsExactlyInAnyOrderElementsOf(cachedDates);

                verify(bookingRepository, never())
                                .findBookingDateRangesForAvailability(
                                                anyLong(),
                                                any(),
                                                any(),
                                                anyCollection());

                verify(cacheService, never())
                                .cacheUnavailableDates(anyLong(), any(), anySet(), anyString());
        }

        @Test
        void shouldQueryDatabaseAndPopulateCacheOnCacheMiss() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty());

                BookingDateRange range = mock(BookingDateRange.class);

                when(range.getCheckInDate())
                                .thenReturn(LocalDate.of(2026, 12, 10));

                when(range.getCheckOutDate())
                                .thenReturn(LocalDate.of(2026, 12, 13));

                when(bookingRepository.findBookingDateRangesForAvailability(
                                eq(propertyId),
                                eq(LocalDate.of(2026, 12, 1)),
                                eq(LocalDate.of(2027, 1, 1)),
                                eq(List.of(BookingStatus.PENDING, BookingStatus.CONFIRMED))))
                                .thenReturn(List.of(range));

                Set<LocalDate> result = availabilityService.getUnavailableDates(propertyId, month);

                Set<LocalDate> expected = Set.of(
                                LocalDate.of(2026, 12, 10),
                                LocalDate.of(2026, 12, 11),
                                LocalDate.of(2026, 12, 12));

                assertThat(result).containsExactlyInAnyOrderElementsOf(expected);

                verify(bookingRepository).findBookingDateRangesForAvailability(
                                eq(propertyId),
                                eq(LocalDate.of(2026, 12, 1)),
                                eq(LocalDate.of(2027, 1, 1)),
                                eq(List.of(BookingStatus.PENDING, BookingStatus.CONFIRMED)));

                verify(cacheService).cacheUnavailableDates(
                                propertyId,
                                month,
                                expected,
                                "0");
        }

        @Test
        void shouldCacheEmptyCalendarWhenNoBookingsExist() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty());

                when(bookingRepository.findBookingDateRangesForAvailability(
                                anyLong(),
                                any(),
                                any(),
                                anyCollection())).thenReturn(List.of());

                Set<LocalDate> result = availabilityService.getUnavailableDates(propertyId, month);

                assertThat(result).isEmpty();

                verify(cacheService).cacheUnavailableDates(
                                propertyId,
                                month,
                                Set.of(),
                                "0");
        }

        @Test
        void shouldClipBookingDatesToRequestedMonth() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty());

                BookingDateRange range = mock(BookingDateRange.class);

                // Booking starts in November and ends in December.
                when(range.getCheckInDate())
                                .thenReturn(LocalDate.of(2026, 11, 28));

                when(range.getCheckOutDate())
                                .thenReturn(LocalDate.of(2026, 12, 3));

                when(bookingRepository.findBookingDateRangesForAvailability(
                                anyLong(),
                                any(),
                                any(),
                                anyCollection())).thenReturn(List.of(range));

                Set<LocalDate> result = availabilityService.getUnavailableDates(propertyId, month);

                assertThat(result).containsExactlyInAnyOrder(
                                LocalDate.of(2026, 12, 1),
                                LocalDate.of(2026, 12, 2));
        }
}
