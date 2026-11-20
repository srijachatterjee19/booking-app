package com.example.booking_api.availability.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
public class AvailabilityCacheService {

    private static final Logger log =
            LoggerFactory.getLogger(AvailabilityCacheService.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration ttl;

    public AvailabilityCacheService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${app.cache.availability.ttl:PT6H}") Duration ttl) {

        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ttl = ttl;
    }

    public Optional<Set<LocalDate>> getUnavailableDates(
            Long propertyId,
            YearMonth month) {

        String key = AvailabilityCacheKey.forMonth(propertyId, month);

        final String cachedValue;

        try {
            cachedValue = redisTemplate.opsForValue().get(key);
        } catch (DataAccessException exception) {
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
                log.warn("Could not evict invalid cache entry: {}", key,
                        evictionException);
            }

            return Optional.empty();
        }
    }

    public void cacheUnavailableDates(
            Long propertyId,
            YearMonth month,
            Set<LocalDate> unavailableDates) {

        String key = AvailabilityCacheKey.forMonth(propertyId, month);

        try {
            Set<String> dates = unavailableDates.stream()
                    .map(LocalDate::toString)
                    .collect(Collectors.toCollection(TreeSet::new));

            String serializedDates = objectMapper.writeValueAsString(dates);

            redisTemplate.opsForValue().set(key, serializedDates, ttl);

        } catch (JacksonException exception) {
            log.error("Could not serialize availability cache for key {}",
                    key, exception);

        } catch (DataAccessException exception) {
            log.warn("Redis write failed for key {}. Availability result will not be cached.",
                    key, exception);
        }
    }

    public void evictMonth(Long propertyId, YearMonth month) {

        String key = AvailabilityCacheKey.forMonth(propertyId, month);

        try {
            redisTemplate.delete(key);

        } catch (DataAccessException exception) {
            log.error("Redis cache invalidation failed for key {}. Cached data may remain stale until expiry.",
                    key, exception);
        }
    }
}
