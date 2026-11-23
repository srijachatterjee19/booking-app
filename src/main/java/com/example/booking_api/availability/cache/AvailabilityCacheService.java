package com.example.booking_api.availability.cache;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class AvailabilityCacheService {

    private static final Logger log =
            LoggerFactory.getLogger(AvailabilityCacheService.class);

    private static final DefaultRedisScript<Long> CACHE_IF_VERSION_MATCHES =
            new DefaultRedisScript<>("""
                if (redis.call('GET', KEYS[1]) or '0') == ARGV[1] then
                    redis.call('PSETEX', KEYS[2], ARGV[3], ARGV[2])
                    return 1
                end
                return 0
                """, Long.class);

    private static final DefaultRedisScript<Long> INCREMENT_VERSION_AND_EVICT =
            new DefaultRedisScript<>("""
                redis.call('INCR', KEYS[1])
                redis.call('DEL', KEYS[2])
                return 1
                """, Long.class);

    private static final Duration LOCK_TTL = Duration.ofSeconds(30);

    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT =
            new DefaultRedisScript<>("""
                if redis.call('GET', KEYS[1]) == ARGV[1] then
                    return redis.call('DEL', KEYS[1])
                end
                return 0
                """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration ttl;
    private final Counter writeRejectedCounter;
    private final Counter redisReadErrorCounter;
    private final Counter redisWriteErrorCounter;
    private final Counter redisInvalidateErrorCounter;
    private final Counter redisLockErrorCounter;
    private final Counter invalidationSuccessCounter;
    private final Counter invalidationFailureCounter;

    public AvailabilityCacheService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${app.cache.availability.ttl:PT6H}") Duration ttl,
            MeterRegistry meterRegistry) {

        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ttl = ttl;

        this.writeRejectedCounter = Counter.builder("availability.cache.write.rejected")
                .description("Cache writes rejected because the month's generation changed")
                .register(meterRegistry);

        this.redisReadErrorCounter = redisErrorCounter(meterRegistry, "read");
        this.redisWriteErrorCounter = redisErrorCounter(meterRegistry, "write");
        this.redisInvalidateErrorCounter = redisErrorCounter(meterRegistry, "invalidate");
        this.redisLockErrorCounter = redisErrorCounter(meterRegistry, "lock");

        this.invalidationSuccessCounter = invalidationCounter(meterRegistry, "success");
        this.invalidationFailureCounter = invalidationCounter(meterRegistry, "failure");
    }

    private static Counter invalidationCounter(MeterRegistry meterRegistry, String outcome) {
        return Counter.builder("availability.cache.invalidations")
                .description("Monthly cache invalidations after a booking change, by outcome")
                .tag("outcome", outcome)
                .register(meterRegistry);
    }

    private static Counter redisErrorCounter(MeterRegistry meterRegistry, String operation) {
        return Counter.builder("availability.cache.redis.errors")
                .description("Redis operations that failed with a DataAccessException")
                .tag("operation", operation)
                .register(meterRegistry);
    }

    public Optional<Set<LocalDate>> getUnavailableDates(
            Long propertyId,
            YearMonth month) {

        String key = AvailabilityCacheKey.forMonth(propertyId, month);

        final String cachedValue;

        try {
            cachedValue = redisTemplate.opsForValue().get(key);
        } catch (DataAccessException exception) {
            redisReadErrorCounter.increment();
            log.warn("Redis read failed for key {}. Falling back to database.",
                    key, exception);
            return Optional.empty();
        }

        if (cachedValue == null) {
            return Optional.empty();
        }

        try {
            Set<String> dates = objectMapper.readValue(
                    cachedValue,
                    new TypeReference<Set<String>>() {}
            );

            Set<LocalDate> unavailableDates = dates.stream()
                    .map(LocalDate::parse)
                    .collect(Collectors.toUnmodifiableSet());

            return Optional.of(unavailableDates);

        } catch (RuntimeException exception) {
            log.warn("Invalid availability cache entry for key {}. Treating as cache miss.",
                    key, exception);

            try {
                redisTemplate.delete(key);
            } catch (DataAccessException evictionException) {
                redisWriteErrorCounter.increment();
                log.warn("Could not evict invalid cache entry: {}", key,
                        evictionException);
            }

            return Optional.empty();
        }
    }

    public Optional<String> getGeneration(Long propertyId, YearMonth month) {
        String versionKey = AvailabilityCacheKey.versionForMonth(propertyId, month);

        try {
            String generation = redisTemplate.opsForValue().get(versionKey);
            return Optional.ofNullable(generation).or(() -> Optional.of("0"));
        } catch (DataAccessException exception) {
            redisReadErrorCounter.increment();
            log.warn("Could not read availability cache generation for {}",
                    versionKey, exception);
            return Optional.empty();
        }
    }

    public void cacheUnavailableDates(
            Long propertyId,
            YearMonth month,
            Set<LocalDate> unavailableDates,
            String expectedGeneration) {

        String cacheKey = AvailabilityCacheKey.forMonth(propertyId, month);
        String versionKey = AvailabilityCacheKey.versionForMonth(propertyId, month);

        try {
            Set<String> dates = unavailableDates.stream()
                    .map(LocalDate::toString)
                    .collect(Collectors.toCollection(TreeSet::new));

            String serializedDates = objectMapper.writeValueAsString(dates);

            Long result = redisTemplate.execute(
                    CACHE_IF_VERSION_MATCHES,
                    List.of(versionKey, cacheKey),
                    expectedGeneration,
                    serializedDates,
                    String.valueOf(ttl.toMillis())
            );

            if (result != null && result == 0L) {
                writeRejectedCounter.increment();
                log.debug("Skipped stale availability cache write for {}", cacheKey);
            }

        } catch (JacksonException exception) {
            log.error("Could not serialize availability cache for {}",
                    cacheKey, exception);
        } catch (DataAccessException exception) {
            redisWriteErrorCounter.increment();
            log.warn("Redis cache write failed for {}", cacheKey, exception);
        }
    }

    public void evictMonth(Long propertyId, YearMonth month) {
        String cacheKey = AvailabilityCacheKey.forMonth(propertyId, month);
        String versionKey = AvailabilityCacheKey.versionForMonth(propertyId, month);

        try {
            redisTemplate.execute(
                    INCREMENT_VERSION_AND_EVICT,
                    List.of(versionKey, cacheKey)
            );
            invalidationSuccessCounter.increment();
        } catch (DataAccessException exception) {
            invalidationFailureCounter.increment();
            redisInvalidateErrorCounter.increment();
            log.error("Redis cache invalidation failed for {}",
                    cacheKey, exception);
        }
    }

    public Optional<String> tryAcquireLock(Long propertyId, YearMonth month) {
        String lockKey = AvailabilityCacheKey.lockForMonth(propertyId, month);
        String token = UUID.randomUUID().toString();

        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(lockKey, token, LOCK_TTL);

            return Boolean.TRUE.equals(acquired)
                    ? Optional.of(token)
                    : Optional.empty();

        } catch (DataAccessException exception) {
            redisLockErrorCounter.increment();
            log.warn("Could not acquire availability cache lock: {}", lockKey,
                    exception);
            return Optional.empty();
        }
    }

    public void releaseLock(Long propertyId, YearMonth month, String token) {
        String lockKey = AvailabilityCacheKey.lockForMonth(propertyId, month);

        try {
            redisTemplate.execute(
                    RELEASE_LOCK_SCRIPT,
                    List.of(lockKey),
                    token
            );
        } catch (DataAccessException exception) {
            redisLockErrorCounter.increment();
            log.warn("Could not release availability cache lock: {}", lockKey,
                    exception);
        }
    }
}
