package com.example.booking_api.availability.cache;

import org.junit.jupiter.api.Test;

import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class AvailabilityCacheKeyTest {

    @Test
    void shouldGenerateMonthlyAvailabilityCacheKey() {
        String key = AvailabilityCacheKey.forMonth(
            101L,
            YearMonth.of(2026, 12)
        );

        assertThat(key)
            .isEqualTo("availability:property:101:2026-12");
    }
}
