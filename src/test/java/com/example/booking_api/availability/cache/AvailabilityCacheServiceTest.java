package com.example.booking_api.availability.cache;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AvailabilityCacheServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private AvailabilityCacheService cacheService;
    private MeterRegistry meterRegistry;

    private final Long propertyId = 101L;
    private final YearMonth month = YearMonth.of(2026, 12);
    private final String key = "availability:property:101:2026-12";
    private final String versionKey = "availability:property:101:2026-12:version";
    private final String lockKey = "availability:property:101:2026-12:lock";
    private final Duration ttl = Duration.ofHours(6);

    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        meterRegistry = new SimpleMeterRegistry();

        cacheService = new AvailabilityCacheService(
                redisTemplate,
                new ObjectMapper(),
                ttl,
                meterRegistry
        );
    }

    @Test
    void shouldReturnEmptyWhenCacheMisses() {
        when(valueOperations.get(key)).thenReturn(null);

        Optional<Set<LocalDate>> result =
                cacheService.getUnavailableDates(propertyId, month);

        assertThat(result).isEmpty();
        verify(valueOperations).get(key);
    }

    @Test
    void shouldReturnUnavailableDatesWhenCacheHits() {
        when(valueOperations.get(key))
                .thenReturn("[\"2026-12-10\",\"2026-12-11\"]");

        Optional<Set<LocalDate>> result =
                cacheService.getUnavailableDates(propertyId, month);

        assertThat(result).isPresent();
        assertThat(result.get()).containsExactlyInAnyOrder(
                LocalDate.of(2026, 12, 10),
                LocalDate.of(2026, 12, 11)
        );
    }

    @Test
    void shouldCacheUnavailableDatesWithTtl() {
        Set<LocalDate> dates = Set.of(
                LocalDate.of(2026, 12, 10),
                LocalDate.of(2026, 12, 11)
        );

        cacheService.cacheUnavailableDates(propertyId, month, dates, "0");

        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(List.of(versionKey, key)),
                eq("0"),
                eq("[\"2026-12-10\",\"2026-12-11\"]"),
                eq(String.valueOf(ttl.toMillis()))
        );
    }

    @Test
    void shouldCacheAnEmptyAvailabilityCalendar() {
        cacheService.cacheUnavailableDates(propertyId, month, Set.of(), "0");

        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(List.of(versionKey, key)),
                eq("0"),
                eq("[]"),
                eq(String.valueOf(ttl.toMillis()))
        );
    }

    @Test
    void shouldEvictMonthlyAvailabilityCache() {
        cacheService.evictMonth(propertyId, month);

        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(List.of(versionKey, key))
        );
    }

    @Test
    void shouldReturnCacheMissWhenRedisReadFails() {

        when(valueOperations.get(key))
                .thenThrow(new DataAccessResourceFailureException(
                        "Redis unavailable"
                ));

        Optional<Set<LocalDate>> result =
                cacheService.getUnavailableDates(propertyId, month);

        assertThat(result).isEmpty();
    }

    @Test
    void shouldNotFailWhenRedisWriteFails() {

        doThrow(new DataAccessResourceFailureException(
                "Redis unavailable"
        )).when(redisTemplate).execute(
                any(RedisScript.class),
                anyList(),
                any(),
                any(),
                any()
        );

        Set<LocalDate> dates = Set.of(
                LocalDate.of(2026, 12, 10)
        );

        org.assertj.core.api.Assertions.assertThatCode(() ->
                cacheService.cacheUnavailableDates(propertyId, month, dates, "0")
        ).doesNotThrowAnyException();
    }

    @Test
    void shouldNotFailWhenRedisEvictionFails() {

        when(redisTemplate.execute(any(RedisScript.class), anyList()))
                .thenThrow(new DataAccessResourceFailureException(
                        "Redis unavailable"
                ));

        org.assertj.core.api.Assertions.assertThatCode(() ->
                cacheService.evictMonth(propertyId, month)
        ).doesNotThrowAnyException();
    }

    @Test
    void shouldReturnTokenWhenLockIsAvailable() {

        when(valueOperations.setIfAbsent(
                eq(lockKey), anyString(), eq(Duration.ofSeconds(30))))
                .thenReturn(true);

        Optional<String> token = cacheService.tryAcquireLock(propertyId, month);

        assertThat(token).isPresent();
        verify(valueOperations).setIfAbsent(
                lockKey, token.get(), Duration.ofSeconds(30));
    }

    @Test
    void shouldReturnEmptyWhenLockIsAlreadyHeld() {

        when(valueOperations.setIfAbsent(
                eq(lockKey), anyString(), any(Duration.class)))
                .thenReturn(false);

        Optional<String> token = cacheService.tryAcquireLock(propertyId, month);

        assertThat(token).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenRedisFailsDuringLockAcquisition() {

        when(valueOperations.setIfAbsent(
                eq(lockKey), anyString(), any(Duration.class)))
                .thenThrow(new DataAccessResourceFailureException(
                        "Redis unavailable"
                ));

        Optional<String> token = cacheService.tryAcquireLock(propertyId, month);

        assertThat(token).isEmpty();
    }

    @Test
    void shouldCountRejectedWriteWhenGenerationChanged() {

        when(redisTemplate.execute(
                any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn(0L);

        cacheService.cacheUnavailableDates(propertyId, month, Set.of(), "0");

        assertThat(meterRegistry.get("availability.cache.write.rejected")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void shouldNotCountAcceptedWrite() {

        when(redisTemplate.execute(
                any(RedisScript.class), anyList(), any(), any(), any()))
                .thenReturn(1L);

        cacheService.cacheUnavailableDates(propertyId, month, Set.of(), "0");

        assertThat(meterRegistry.get("availability.cache.write.rejected")
                .counter().count()).isZero();
    }

    // --- availability.cache.redis.errors{operation=...} ---

    private double redisErrors(String operation) {
        return meterRegistry.get("availability.cache.redis.errors")
                .tag("operation", operation)
                .counter().count();
    }

    @Test
    void shouldRegisterRedisErrorCountersAtZero() {
        assertThat(redisErrors("read")).isZero();
        assertThat(redisErrors("write")).isZero();
        assertThat(redisErrors("invalidate")).isZero();
        assertThat(redisErrors("lock")).isZero();
    }

    @Test
    void shouldCountReadErrorWhenRedisReadFails() {
        when(valueOperations.get(key))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        cacheService.getUnavailableDates(propertyId, month);

        assertThat(redisErrors("read")).isEqualTo(1.0);
        assertThat(redisErrors("write")).isZero();
        assertThat(redisErrors("invalidate")).isZero();
        assertThat(redisErrors("lock")).isZero();
    }

    @Test
    void shouldCountReadErrorWhenGenerationReadFails() {
        when(valueOperations.get(versionKey))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        Optional<String> generation = cacheService.getGeneration(propertyId, month);

        assertThat(generation).isEmpty();
        assertThat(redisErrors("read")).isEqualTo(1.0);
    }

    @Test
    void shouldCountWriteErrorWhenRedisWriteFails() {
        when(redisTemplate.execute(
                any(RedisScript.class), anyList(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        cacheService.cacheUnavailableDates(propertyId, month, Set.of(), "0");

        assertThat(redisErrors("write")).isEqualTo(1.0);
        assertThat(redisErrors("read")).isZero();
    }

    @Test
    void shouldCountWriteErrorWhenEvictingCorruptEntryFails() {
        when(valueOperations.get(key)).thenReturn("not-json");
        when(redisTemplate.delete(key))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        Optional<Set<LocalDate>> result =
                cacheService.getUnavailableDates(propertyId, month);

        assertThat(result).isEmpty();
        assertThat(redisErrors("write")).isEqualTo(1.0);
        assertThat(redisErrors("read")).isZero();
    }

    @Test
    void shouldCountInvalidateErrorWhenEvictionFails() {
        when(redisTemplate.execute(any(RedisScript.class), anyList()))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        cacheService.evictMonth(propertyId, month);

        assertThat(redisErrors("invalidate")).isEqualTo(1.0);
        assertThat(redisErrors("write")).isZero();
    }

    @Test
    void shouldCountLockErrorWhenLockAcquisitionFails() {
        when(valueOperations.setIfAbsent(
                eq(lockKey), anyString(), any(Duration.class)))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        cacheService.tryAcquireLock(propertyId, month);

        assertThat(redisErrors("lock")).isEqualTo(1.0);
    }

    @Test
    void shouldCountLockErrorWhenLockReleaseFails() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        cacheService.releaseLock(propertyId, month, "token");

        assertThat(redisErrors("lock")).isEqualTo(1.0);
    }

    @Test
    void shouldNotCountRedisErrorsWhenOperationsSucceed() {
        when(valueOperations.get(key)).thenReturn("[\"2026-12-10\"]");
        when(valueOperations.setIfAbsent(
                eq(lockKey), anyString(), any(Duration.class)))
                .thenReturn(true);

        cacheService.getUnavailableDates(propertyId, month);
        cacheService.cacheUnavailableDates(propertyId, month, Set.of(), "0");
        cacheService.evictMonth(propertyId, month);
        cacheService.tryAcquireLock(propertyId, month);

        assertThat(redisErrors("read")).isZero();
        assertThat(redisErrors("write")).isZero();
        assertThat(redisErrors("invalidate")).isZero();
        assertThat(redisErrors("lock")).isZero();
    }

    // --- availability.cache.invalidations{outcome=...} ---

    private double invalidations(String outcome) {
        return meterRegistry.get("availability.cache.invalidations")
                .tag("outcome", outcome)
                .counter().count();
    }

    @Test
    void shouldRegisterInvalidationCountersAtZero() {
        assertThat(invalidations("success")).isZero();
        assertThat(invalidations("failure")).isZero();
    }

    @Test
    void shouldCountSuccessfulInvalidation() {
        cacheService.evictMonth(propertyId, month);

        assertThat(invalidations("success")).isEqualTo(1.0);
        assertThat(invalidations("failure")).isZero();
    }

    @Test
    void shouldCountFailedInvalidation() {
        when(redisTemplate.execute(any(RedisScript.class), anyList()))
                .thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        cacheService.evictMonth(propertyId, month);

        assertThat(invalidations("failure")).isEqualTo(1.0);
        assertThat(invalidations("success")).isZero();
    }

    // A miss (key absent) is normal behaviour, not a Redis error.
    @Test
    void shouldNotCountCacheMissAsRedisError() {
        when(valueOperations.get(key)).thenReturn(null);

        cacheService.getUnavailableDates(propertyId, month);

        assertThat(redisErrors("read")).isZero();
    }
}
