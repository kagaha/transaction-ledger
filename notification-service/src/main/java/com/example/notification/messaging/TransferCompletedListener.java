package com.example.notification.messaging;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Receives TransferCompleted messages from Kafka. */
@Component
public class TransferCompletedListener {

    private static final Logger log = LoggerFactory.getLogger(TransferCompletedListener.class);

    private final JsonMapper jsonMapper;
    private final NotificationService notificationService;

    public TransferCompletedListener(JsonMapper jsonMapper, NotificationService notificationService) {
        this.jsonMapper = jsonMapper;
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = EventTopics.TRANSFER_COMPLETED)
    public void onMessage(String payload) {
        TransferCompletedEvent event;
        try {
            event = jsonMapper.readValue(payload, TransferCompletedEvent.class);
        } catch (JacksonException e) {
            // Not valid JSON, or the event fails its own validation. Retrying would give the same result.
            throw new PoisonMessageException("Cannot read TransferCompleted message", e);
        }

        log.info("Received event {} (reference {})", event.eventId(), event.referenceId());
        notificationService.process(event);
    }
}
