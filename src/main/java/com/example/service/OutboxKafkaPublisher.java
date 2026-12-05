package com.example.service;

import com.example.dto.BookingEventMessage;
import com.example.entities.OutboxEvent;
import com.example.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(
        name = "app.kafka.enabled",
        havingValue = "true",
        matchIfMissing = true)
public class OutboxKafkaPublisher {

    private static final Logger log =
            LoggerFactory.getLogger(OutboxKafkaPublisher.class);

    private static final int BATCH_SIZE = 20;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public OutboxKafkaPublisher(
            OutboxEventRepository outboxEventRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${app.kafka.publisher.fixed-delay-ms:1000}")
    @Transactional
    public void publishPendingEvents() {
        List<OutboxEvent> events =
                outboxEventRepository.lockUnpublishedBatch(BATCH_SIZE);

        for (OutboxEvent event : events) {
            try {
                BookingEventMessage message = new BookingEventMessage(
                        event.getEventId(),
                        event.getAggregateType(),
                        event.getAggregateId(),
                        event.getEventType(),
                        event.getOccurredAt(),
                        objectMapper.readTree(event.getPayload()));

                String json = objectMapper.writeValueAsString(message);

                kafkaTemplate.send(
                                "booking-events",
                                event.getAggregateId(),
                                json)
                        .get(10, TimeUnit.SECONDS);

                event.markPublished(Instant.now());
                log.info("Published outbox event {}", event.getEventId());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                        "Interrupted while publishing outbox event "
                                + event.getEventId(),
                        exception);
            } catch (Exception exception) {
                // Roll back the batch. These rows remain unpublished and retry next poll.
                throw new IllegalStateException(
                        "Could not publish outbox event " + event.getEventId(),
                        exception);
            }
        }
    }
}
