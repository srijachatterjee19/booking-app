package com.example.booking_api.availability.event;

import com.example.booking_api.availability.cache.AvailabilityCacheService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
class AvailabilityCacheInvalidationIntegrationTest {

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private AvailabilityCacheService cacheService;

    @Test
    void shouldInvalidateAffectedMonthsAfterTransactionCommits() {

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        AvailabilityChangedEvent event = new AvailabilityChangedEvent(
                101L,
                LocalDate.of(2026, 12, 28),
                LocalDate.of(2027, 1, 5)
        );

        transaction.executeWithoutResult(status ->
                eventPublisher.publishEvent(event)
        );

        verify(cacheService).evictMonth(
                101L, YearMonth.of(2026, 12)
        );

        verify(cacheService).evictMonth(
                101L, YearMonth.of(2027, 1)
        );

        verifyNoMoreInteractions(cacheService);
    }

    @Test
    void shouldNotInvalidateCacheWhenTransactionRollsBack() {

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        AvailabilityChangedEvent event = new AvailabilityChangedEvent(
                101L,
                LocalDate.of(2026, 12, 10),
                LocalDate.of(2026, 12, 15)
        );

        transaction.executeWithoutResult(status -> {
            eventPublisher.publishEvent(event);
            status.setRollbackOnly();
        });

        verifyNoInteractions(cacheService);
    }
}
