package com.example.booking_api.availability.cache;

import org.springframework.beans.factory.annotation.Value;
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

        String cachedValue = redisTemplate.opsForValue().get(key);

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
            throw new IllegalStateException(
                    "Failed to deserialize availability cache for key: " + key,
                    exception
            );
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

            redisTemplate.opsForValue().set(
                    key,
                    serializedDates,
                    ttl
            );

        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "Failed to serialize availability cache for key: " + key,
                    exception
            );
        }
    }

    public void evictMonth(Long propertyId, YearMonth month) {
        String key = AvailabilityCacheKey.forMonth(propertyId, month);
        redisTemplate.delete(key);
    }
}
