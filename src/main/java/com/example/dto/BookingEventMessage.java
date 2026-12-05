package com.example.dto;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

public record BookingEventMessage(
        UUID eventId,
        String aggregateType,
        String aggregateId,
        String eventType,
        Instant occurredAt,
        JsonNode payload) {
}
