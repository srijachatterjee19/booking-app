package com.example.booking_api.availability.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.YearMonth;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

// Runs the release-lock Lua script against a real Redis instance,
// so its compare-and-delete behaviour is actually exercised.
@SpringBootTest
@ActiveProfiles("test")
class AvailabilityCacheLockIntegrationTest {

    @Autowired
    private AvailabilityCacheService cacheService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    private final Long propertyId = 990_001L;
    private final YearMonth month = YearMonth.of(2026, 12);
    private final String lockKey =
            AvailabilityCacheKey.lockForMonth(propertyId, month);

    @AfterEach
    void cleanUp() {
        redisTemplate.delete(lockKey);
    }

    @Test
    void shouldDeleteLockWhenReleasedWithCorrectToken() {

        Optional<String> token = cacheService.tryAcquireLock(propertyId, month);
        assertThat(token).isPresent();

        cacheService.releaseLock(propertyId, month, token.get());

        assertThat(redisTemplate.hasKey(lockKey)).isFalse();
    }

    @Test
    void shouldKeepLockWhenReleasedWithIncorrectToken() {

        Optional<String> token = cacheService.tryAcquireLock(propertyId, month);
        assertThat(token).isPresent();

        cacheService.releaseLock(propertyId, month, "some-other-token");

        assertThat(redisTemplate.opsForValue().get(lockKey))
                .isEqualTo(token.get());
    }
}
