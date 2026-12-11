package com.example.notification.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationType;
import com.example.notification.repository.NotificationRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * INTEGRATION TEST: the whole notification-service with a real Kafka and a real MySQL (both in Docker).
 * We play the role of the ledger-service: we put messages on the topic and watch what the service does.
 */
@SpringBootTest(properties = "notification.dispatcher.enabled=false")
class TransferCompletedConsumerIntegrationTest {

    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    static {
        MYSQL.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    NotificationRepository notificationRepository;

    @Autowired
    JsonMapper jsonMapper;

    @BeforeEach
    void cleanDatabase() {
        notificationRepository.deleteAll();
    }

    @Test
    void transferEvent_createsADebitAndACreditNotification() throws Exception {
        TransferCompletedEvent event = newEvent("REF-A");

        send(event);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(notificationsFor(event)).hasSize(2));

        List<Notification> notifications = notificationsFor(event);
        assertThat(notifications).extracting(Notification::getType)
                .containsExactlyInAnyOrder(NotificationType.DEBIT, NotificationType.CREDIT);
        assertThat(notifications).extracting(Notification::getAccountId)
                .containsExactlyInAnyOrder(event.fromAccountId(), event.toAccountId());
        assertThat(notifications).allSatisfy(n -> assertThat(n.getSubject()).contains("REF-A"));
    }

    @Test
    void sameEventDeliveredTwice_createsNoDuplicates() throws Exception {
        TransferCompletedEvent event = newEvent("REF-DUP");
        TransferCompletedEvent marker = newEvent("REF-MARKER");

        send(event);
        send(event);      // Kafka delivering the same message again
        send(marker);     // sent last: once it is processed, the duplicate has been processed too

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(notificationsFor(marker)).hasSize(2));

        assertThat(notificationsFor(event)).hasSize(2);   // still 2, not 4
    }

    @Test
    void unreadableMessage_goesToTheDeadLetterTopic_andDoesNotBlockTheNextMessage() throws Exception {
        String poison = "this is not json " + UUID.randomUUID();
        TransferCompletedEvent next = newEvent("REF-AFTER-POISON");

        kafkaTemplate.send(EventTopics.TRANSFER_COMPLETED, "1", poison).get();
        send(next);

        // 1. the bad message ends up on the dead-letter topic
        assertThat(topicContainsValue(EventTopics.TRANSFER_COMPLETED_DLT, poison)).isTrue();

        // 2. the valid message behind it was still processed
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(notificationsFor(next)).hasSize(2));
    }

    // ---------------------------------------------------------------- helpers

    private TransferCompletedEvent newEvent(String reference) {
        return TransferCompletedEvent.create(1L, 2L, new BigDecimal("500.00"), reference, "test");
    }

    private void send(TransferCompletedEvent event) throws Exception {
        String json = jsonMapper.writeValueAsString(event);
        kafkaTemplate.send(EventTopics.TRANSFER_COMPLETED, String.valueOf(event.fromAccountId()), json).get();
    }

    private List<Notification> notificationsFor(TransferCompletedEvent event) {
        return notificationRepository.findAll().stream()
                .filter(n -> n.getEventId().equals(event.eventId()))
                .toList();
    }

    /** Reads a topic from the start with a throw-away consumer, until the exact value is seen or time runs out. */
    private boolean topicContainsValue(String topic, String expectedValue) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (expectedValue.equals(record.value())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
