package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.entity.OutboxEvent;
import com.example.transaction_ledger.service.TransferService;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * INTEGRATION TEST: real MySQL + real Kafka (both in Docker).
 * A transfer must travel: transfer -> outbox row -> publisher -> Kafka topic.
 *
 * The publisher is switched on here (AbstractIntegrationTest switches it off for the other tests).
 *
 * @DirtiesContext closes this Spring context when the class is done. Without it the publisher would keep
 * running in the background and publish rows that other test classes expect to stay unpublished.
 */
@TestPropertySource(properties = "outbox.publisher.enabled=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OutboxKafkaIntegrationTest extends AbstractIntegrationTest {

    // Started once for this class, like the MySQL container in AbstractIntegrationTest
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    static {
        KAFKA.start();
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    TransferService transferService;

    @Autowired
    JsonMapper jsonMapper;

    @Test
    void completedTransfer_reachesKafkaExactlyOnce_andIsMarkedPublished() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");

        transferService.transferAmount(request(a, b, "50.00", "KAFKA-1", "rent"));

        OutboxEvent row = outboxEventRepository.findAll().get(0);

        // The publisher runs every second: the row must be marked as sent
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(outboxEventRepository.findById(row.getId()).orElseThrow().getPublishedAt())
                        .isNotNull());

        List<ConsumerRecord<String, String>> records =
                readTopic(EventTopics.TRANSFER_COMPLETED, Set.of(row.getEventId()), 1);

        assertThat(records).hasSize(1);                                   // not lost, not duplicated
        assertThat(records.get(0).key()).isEqualTo(String.valueOf(a));    // key = sending account
        assertThat(records.get(0).value()).isEqualTo(row.getPayload());   // JSON sent unchanged

        TransferCompletedEvent event = jsonMapper.readValue(records.get(0).value(), TransferCompletedEvent.class);
        assertThat(event.fromAccountId()).isEqualTo(a);
        assertThat(event.toAccountId()).isEqualTo(b);
        assertThat(event.amount()).isEqualByComparingTo("50.00");
        assertThat(event.referenceId()).isEqualTo("KAFKA-1");
    }

    @Test
    void severalTransfersFromOneAccount_arriveInTheOrderTheyWereMade() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");

        for (int i = 0; i < 5; i++) {
            transferService.transferAmount(request(a, b, "10.00", "ORDER-" + i, null));
        }

        Set<String> eventIds = outboxEventRepository.findAll().stream()
                .map(OutboxEvent::getEventId)
                .collect(Collectors.toSet());
        assertThat(eventIds).hasSize(5);

        List<ConsumerRecord<String, String>> records =
                readTopic(EventTopics.TRANSFER_COMPLETED, eventIds, 5);

        List<String> referencesInTopicOrder = records.stream()
                .map(r -> jsonMapper.readValue(r.value(), TransferCompletedEvent.class).referenceId())
                .toList();

        assertThat(referencesInTopicOrder)
                .containsExactly("ORDER-0", "ORDER-1", "ORDER-2", "ORDER-3", "ORDER-4");
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Reads the topic from the beginning with a throw-away consumer and returns the records whose value
     * contains one of the given event ids. It waits until at least {@code expected} were found, then keeps
     * listening a little longer, so an unwanted duplicate would also show up.
     */
    private List<ConsumerRecord<String, String>> readTopic(String topic, Set<String> eventIds, int expected) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);

        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            long enoughSince = 0;

            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (eventIds.stream().anyMatch(id -> record.value().contains(id))) {
                        found.add(record);
                    }
                }
                if (found.size() >= expected) {
                    if (enoughSince == 0) {
                        enoughSince = System.nanoTime();
                    } else if (System.nanoTime() - enoughSince > Duration.ofSeconds(3).toNanos()) {
                        break;
                    }
                }
            }
        }
        return found;
    }

    private long createAccount(String name, String balance) {
        Account account = new Account(name);
        account.setBalance(new BigDecimal(balance));
        return accountRepository.save(account).getId();
    }

    private TransferRequest request(long from, long to, String amount, String ref, String description) {
        return new TransferRequest(from, to, new BigDecimal(amount), ref, description);
    }
}
