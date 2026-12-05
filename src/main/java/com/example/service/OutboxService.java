package com.example.service;

import com.example.dto.BookingEventPayload;
import com.example.entities.Booking;
import com.example.entities.OutboxEvent;
import com.example.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class OutboxService {

    static final String AGGREGATE_TYPE_BOOKING = "Booking";
    static final String BOOKING_CREATED = "BookingCreated";
    static final String BOOKING_CANCELLED = "BookingCancelled";

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    public OutboxService(OutboxEventRepository outboxEventRepository, ObjectMapper objectMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    // MANDATORY: the event must be saved in the caller's booking transaction,
    // so a call without one fails instead of committing the event on its own.
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordBookingCreated(Booking booking) {
        record(BOOKING_CREATED, booking);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordBookingCancelled(Booking booking) {
        record(BOOKING_CANCELLED, booking);
    }

    private void record(String eventType, Booking booking) {
        String payload = objectMapper.writeValueAsString(BookingEventPayload.from(booking));

        outboxEventRepository.save(new OutboxEvent(
                AGGREGATE_TYPE_BOOKING,
                String.valueOf(booking.getId()),
                eventType,
                payload));
    }
}
