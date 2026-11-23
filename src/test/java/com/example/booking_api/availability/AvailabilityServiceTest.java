package com.example.booking_api.availability;

import com.example.booking_api.availability.cache.AvailabilityCacheService;
import com.example.enums.BookingStatus;
import com.example.repository.BookingDateRange;
import com.example.repository.BookingRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
        private MeterRegistry meterRegistry;

        private final Long propertyId = 101L;
        private final YearMonth month = YearMonth.of(2026, 12);

        @BeforeEach
        void setUp() {
                bookingRepository = mock(BookingRepository.class);
                cacheService = mock(AvailabilityCacheService.class);
                meterRegistry = new SimpleMeterRegistry();

                availabilityService = new AvailabilityService(
                                bookingRepository,
                                cacheService,
                                meterRegistry);

                when(cacheService.getGeneration(anyLong(), any()))
                                .thenReturn(Optional.of("0"));

                when(cacheService.tryAcquireLock(anyLong(), any()))
                                .thenReturn(Optional.of("token"));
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

        @Test
        void shouldCountCacheHit() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.of(Set.of()));

                availabilityService.getUnavailableDates(propertyId, month);

                assertThat(count("availability.cache.hit")).isEqualTo(1.0);
                assertThat(count("availability.cache.miss")).isZero();
                assertThat(count("availability.cache.database.load")).isZero();
        }

        @Test
        void shouldCountMissLockAcquiredAndDatabaseLoad() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty());

                when(bookingRepository.findBookingDateRangesForAvailability(
                                anyLong(),
                                any(),
                                any(),
                                anyCollection())).thenReturn(List.of());

                availabilityService.getUnavailableDates(propertyId, month);

                assertThat(count("availability.cache.miss")).isEqualTo(1.0);
                assertThat(count("availability.cache.lock.acquired")).isEqualTo(1.0);
                assertThat(count("availability.cache.lock.contended")).isZero();
                assertThat(count("availability.cache.database.load")).isEqualTo(1.0);
        }

        @Test
        void shouldCountLockContentionWhenWaitingRequestReadsPopulatedCache() {

                // First lookup misses; the next lookup (while waiting) hits.
                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty())
                                .thenReturn(Optional.of(Set.of()));

                when(cacheService.tryAcquireLock(anyLong(), any()))
                                .thenReturn(Optional.empty());

                availabilityService.getUnavailableDates(propertyId, month);

                assertThat(count("availability.cache.miss")).isEqualTo(1.0);
                assertThat(count("availability.cache.lock.contended")).isEqualTo(1.0);
                assertThat(count("availability.cache.lock.acquired")).isZero();
                assertThat(count("availability.cache.database.load")).isZero();
        }

        @Test
        void shouldTimeDatabaseQueryOnCacheMiss() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty());

                when(bookingRepository.findBookingDateRangesForAvailability(
                                anyLong(),
                                any(),
                                any(),
                                anyCollection())).thenAnswer(invocation -> {
                                        Thread.sleep(20);
                                        return List.of();
                                });

                availabilityService.getUnavailableDates(propertyId, month);

                var timer = meterRegistry.get("availability.database.query").timer();
                assertThat(timer.count()).isEqualTo(1);
                assertThat(timer.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
                                .isGreaterThanOrEqualTo(20.0);
        }

        @Test
        void shouldNotTimeDatabaseQueryOnCacheHit() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.of(Set.of()));

                availabilityService.getUnavailableDates(propertyId, month);

                assertThat(meterRegistry.get("availability.database.query").timer().count())
                                .isZero();
        }

        @Test
        void shouldTimeFailedDatabaseQuery() {

                when(cacheService.getUnavailableDates(propertyId, month))
                                .thenReturn(Optional.empty());

                when(bookingRepository.findBookingDateRangesForAvailability(
                                anyLong(),
                                any(),
                                any(),
                                anyCollection()))
                                .thenThrow(new org.springframework.dao.QueryTimeoutException("timeout"));

                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                                availabilityService.getUnavailableDates(propertyId, month))
                                .isInstanceOf(org.springframework.dao.QueryTimeoutException.class);

                assertThat(meterRegistry.get("availability.database.query").timer().count())
                                .isEqualTo(1);
        }

        private double count(String name) {
                return meterRegistry.get(name).counter().count();
        }
}
