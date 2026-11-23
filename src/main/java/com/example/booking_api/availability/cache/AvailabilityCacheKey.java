package com.example.booking_api.availability.cache;

import java.time.YearMonth;

public final class AvailabilityCacheKey {

    private static final String PREFIX = "availability:property:";

    private AvailabilityCacheKey() {}

    public static String forMonth(Long propertyId, YearMonth month) {
        return PREFIX + propertyId + ":" + month;
    }

    public static String versionForMonth(Long propertyId, YearMonth month) {
        return forMonth(propertyId, month) + ":version";
    }

    public static String lockForMonth(Long propertyId, YearMonth month) {
        return forMonth(propertyId, month) + ":lock";
    }
}
