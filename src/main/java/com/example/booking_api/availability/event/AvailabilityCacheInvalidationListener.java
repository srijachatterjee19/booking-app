
package com.example.booking_api.availability.event;

import com.example.booking_api.availability.cache.AvailabilityCacheService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.YearMonth;

@Component
public class AvailabilityCacheInvalidationListener {

    private final AvailabilityCacheService cacheService;

    public AvailabilityCacheInvalidationListener(
            AvailabilityCacheService cacheService) {
        this.cacheService = cacheService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleAvailabilityChanged(AvailabilityChangedEvent event) {

        YearMonth currentMonth = YearMonth.from(event.checkInDate());
        YearMonth lastMonth = YearMonth.from(
                event.checkOutDate().minusDays(1));

        while (!currentMonth.isAfter(lastMonth)) {

            cacheService.evictMonth(event.propertyId(), currentMonth);

            currentMonth = currentMonth.plusMonths(1);
        }
    }
}
