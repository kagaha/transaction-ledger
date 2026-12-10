package com.example.transaction_ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.transaction_ledger.entity.OutboxEvent;
import com.example.transaction_ledger.repository.OutboxEventRepository;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/**
 * UNIT TEST of the outbox publisher. Kafka is a mock, so we can make it "fail" on purpose.
 * The rule under test: an event is marked as published ONLY after Kafka confirmed it.
 */
@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OutboxPublisher(outboxEventRepository, kafkaTemplate);
    }

    private OutboxEvent event(String id) {
        return new OutboxEvent(id, "TransferCompleted", "topic-x", "key-" + id, "payload-" + id);
    }

    private CompletableFuture<SendResult<String, String>> kafkaConfirms() {
        return CompletableFuture.completedFuture(null);
    }

    private CompletableFuture<SendResult<String, String>> kafkaFails() {
        return CompletableFuture.failedFuture(new IllegalStateException("broker down"));
    }

    @Test
    @DisplayName("Sends the stored topic, key and payload unchanged, then marks the event published")
    void sendsAndMarksPublished() {
        OutboxEvent e1 = event("e1");
        when(outboxEventRepository.findTop100ByPublishedAtIsNullOrderByIdAsc()).thenReturn(List.of(e1));
        when(kafkaTemplate.send("topic-x", "key-e1", "payload-e1")).thenReturn(kafkaConfirms());

        publisher.publishPending();

        verify(kafkaTemplate).send("topic-x", "key-e1", "payload-e1");
        assertThat(e1.getPublishedAt()).isNotNull();
    }

    @Test
    @DisplayName("Publishes every pending event when Kafka is healthy")
    void publishesAll() {
        OutboxEvent e1 = event("e1");
        OutboxEvent e2 = event("e2");
        when(outboxEventRepository.findTop100ByPublishedAtIsNullOrderByIdAsc()).thenReturn(List.of(e1, e2));
        when(kafkaTemplate.send("topic-x", "key-e1", "payload-e1")).thenReturn(kafkaConfirms());
        when(kafkaTemplate.send("topic-x", "key-e2", "payload-e2")).thenReturn(kafkaConfirms());

        publisher.publishPending();

        assertThat(e1.getPublishedAt()).isNotNull();
        assertThat(e2.getPublishedAt()).isNotNull();
    }

    @Test
    @DisplayName("If Kafka fails, nothing is marked published, so the event is retried later (no event is lost)")
    void kafkaFailureLeavesEventUnpublished() {
        OutboxEvent e1 = event("e1");
        OutboxEvent e2 = event("e2");
        when(outboxEventRepository.findTop100ByPublishedAtIsNullOrderByIdAsc()).thenReturn(List.of(e1, e2));
        when(kafkaTemplate.send("topic-x", "key-e1", "payload-e1")).thenReturn(kafkaFails());

        publisher.publishPending();

        assertThat(e1.getPublishedAt()).isNull();
        assertThat(e2.getPublishedAt()).isNull();
        // It stopped at the first failure, so e2 can never overtake e1
        verify(kafkaTemplate, never()).send("topic-x", "key-e2", "payload-e2");
    }

    @Test
    @DisplayName("A failure on a later event keeps the earlier ones published")
    void laterFailureKeepsEarlierPublished() {
        OutboxEvent e1 = event("e1");
        OutboxEvent e2 = event("e2");
        when(outboxEventRepository.findTop100ByPublishedAtIsNullOrderByIdAsc()).thenReturn(List.of(e1, e2));
        when(kafkaTemplate.send("topic-x", "key-e1", "payload-e1")).thenReturn(kafkaConfirms());
        when(kafkaTemplate.send("topic-x", "key-e2", "payload-e2")).thenReturn(kafkaFails());

        publisher.publishPending();

        assertThat(e1.getPublishedAt()).isNotNull();
        assertThat(e2.getPublishedAt()).isNull();
    }

    @Test
    @DisplayName("Does nothing when there is nothing to publish")
    void nothingPending() {
        when(outboxEventRepository.findTop100ByPublishedAtIsNullOrderByIdAsc()).thenReturn(List.of());

        publisher.publishPending();

        verifyNoInteractions(kafkaTemplate);
    }
}
