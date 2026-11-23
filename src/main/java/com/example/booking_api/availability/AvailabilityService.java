
package com.example.booking_api.availability;

import com.example.booking_api.availability.cache.AvailabilityCacheService;
import com.example.enums.BookingStatus;
import com.example.repository.BookingDateRange;
import com.example.repository.BookingRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

@Service
public class AvailabilityService {

    private static final List<BookingStatus> ACTIVE_STATUSES = List.of(BookingStatus.PENDING, BookingStatus.CONFIRMED);

    private static final int CACHE_WAIT_ATTEMPTS = 50;
    private static final long CACHE_WAIT_INTERVAL_MS = 100;

    private final BookingRepository bookingRepository;
    private final AvailabilityCacheService cacheService;

    private final Counter cacheHitCounter;
    private final Counter cacheMissCounter;
    private final Counter lockAcquiredCounter;
    private final Counter lockContendedCounter;
    private final Counter databaseLoadCounter;
    private final Timer databaseQueryTimer;

    public AvailabilityService(
            BookingRepository bookingRepository,
            AvailabilityCacheService cacheService,
            MeterRegistry meterRegistry) {
        this.bookingRepository = bookingRepository;
        this.cacheService = cacheService;

        this.cacheHitCounter = Counter.builder("availability.cache.hit")
                .description("Monthly availability served from Redis on the first lookup")
                .register(meterRegistry);
        this.cacheMissCounter = Counter.builder("availability.cache.miss")
                .description("Monthly availability not found in Redis on the first lookup")
                .register(meterRegistry);
        this.lockAcquiredCounter = Counter.builder("availability.cache.lock.acquired")
                .description("Cache misses that acquired the loader lock")
                .register(meterRegistry);
        this.lockContendedCounter = Counter.builder("availability.cache.lock.contended")
                .description("Cache misses that found the loader lock already held or unavailable")
                .register(meterRegistry);
        this.databaseLoadCounter = Counter.builder("availability.cache.database.load")
                .description("Monthly availability queries sent to PostgreSQL")
                .register(meterRegistry);
        this.databaseQueryTimer = Timer.builder("availability.database.query")
                .description("Time spent running the monthly availability query in PostgreSQL")
                .register(meterRegistry);
    }

    public Set<LocalDate> getUnavailableDates(
            Long propertyId, YearMonth month) {

        // First cache check: the common fast path.
        var cachedDates = cacheService.getUnavailableDates(propertyId, month);

        if (cachedDates.isPresent()) {
            cacheHitCounter.increment();
            return cachedDates.get();
        }

        cacheMissCounter.increment();

        // Try to become the cache loader.
        var lockToken = cacheService.tryAcquireLock(propertyId, month);

        if (lockToken.isEmpty()) {
            lockContendedCounter.increment();

            // Another request may be loading this month.
            var populatedCache = waitForCache(propertyId, month);

            if (populatedCache.isPresent()) {
                return populatedCache.get();
            }

            // Redis may be unavailable, or the lock owner may be slow.
            // Preserve availability by falling back to PostgreSQL.
            return loadFromDatabase(propertyId, month, null);
        }

        lockAcquiredCounter.increment();

        try {
            // Another request may have populated the cache just before
            // this request acquired the lock.
            cachedDates = cacheService.getUnavailableDates(propertyId, month);

            if (cachedDates.isPresent()) {
                return cachedDates.get();
            }

            String generation = cacheService
                    .getGeneration(propertyId, month)
                    .orElse(null);

            return loadFromDatabase(propertyId, month, generation);

        } finally {
            cacheService.releaseLock(
                    propertyId, month, lockToken.get()
            );
        }
    }

    private Optional<Set<LocalDate>> waitForCache(
            Long propertyId, YearMonth month) {

        for (int attempt = 0; attempt < CACHE_WAIT_ATTEMPTS; attempt++) {

            try {
                Thread.sleep(CACHE_WAIT_INTERVAL_MS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }

            var cachedDates = cacheService.getUnavailableDates(propertyId, month);

            if (cachedDates.isPresent()) {
                return cachedDates;
            }
        }

        return Optional.empty();
    }

    private Set<LocalDate> loadFromDatabase(
            Long propertyId,
            YearMonth month,
            String generation) {

        databaseLoadCounter.increment();

        LocalDate monthStart = month.atDay(1);
        LocalDate monthEnd = month.plusMonths(1).atDay(1);

        // Times only the PostgreSQL query (failed queries included), not the
        // date expansion or the cache write that follow.
        Collection<BookingDateRange> bookingRanges = databaseQueryTimer.record(() ->
                bookingRepository.findBookingDateRangesForAvailability(
                        propertyId,
                        monthStart,
                        monthEnd,
                        ACTIVE_STATUSES
                ));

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

        if (generation != null) {
            cacheService.cacheUnavailableDates(
                    propertyId,
                    month,
                    unavailableDates,
                    generation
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
