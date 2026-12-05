package com.example.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@ConditionalOnProperty(
        name = "app.kafka.enabled",
        havingValue = "true",
        matchIfMissing = true)
public class KafkaTopicConfiguration {

    @Bean
    NewTopic bookingEventsTopic() {
        return TopicBuilder.name("booking-events")
                .partitions(1)
                .replicas(1)
                .build();
    }
}
