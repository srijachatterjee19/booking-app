package com.example.dto;

import java.math.BigDecimal;

/** A property, as listed in the UI's property picker. */
public record PropertySummary(Long id, String name, String location, BigDecimal nightlyRate) {
}
