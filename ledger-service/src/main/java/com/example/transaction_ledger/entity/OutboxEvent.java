package com.example.transaction_ledger.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * One row in the transactional outbox: an event that must be sent to Kafka.
 * Rows are written inside the business transaction and sent later by the publisher.
 */
@Entity
@Table(name = "outbox_events")
@Getter
@NoArgsConstructor
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, updatable = false, length = 36)
    private String eventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 100)
    private String eventType;

    @Column(nullable = false, updatable = false, length = 200)
    private String topic;

    /** Kafka message key. Messages with the same key stay in order. */
    @Column(name = "message_key", nullable = false, updatable = false, length = 100)
    private String messageKey;

    /** The event as JSON. */
    @Column(nullable = false, updatable = false, length = 4000)
    private String payload;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;

    /** null until the event has been handed to Kafka. */
    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    public OutboxEvent(String eventId, String eventType, String topic, String messageKey, String payload) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.topic = topic;
        this.messageKey = messageKey;
        this.payload = payload;
    }

    public void markPublished(LocalDateTime when) {
        this.publishedAt = when;
    }
}
