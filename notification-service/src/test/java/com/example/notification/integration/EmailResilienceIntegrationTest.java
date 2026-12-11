package com.example.notification.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationStatus;
import com.example.notification.repository.NotificationRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * INTEGRATION TEST: what happens when the mail server is DOWN.
 * Here the mail port points to nothing, so every send fails. We expect:
 *  - no notification is lost: it stays RECORDED, with the error and the attempt count saved
 *  - the circuit breaker opens, so the service stops hammering a dead server
 *  - the service itself keeps working (the events were still consumed and stored)
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EmailResilienceIntegrationTest {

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
        // Nothing listens on port 1, so connecting fails immediately
        registry.add("spring.mail.host", () -> "localhost");
        registry.add("spring.mail.port", () -> "1");
    }

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    NotificationRepository notificationRepository;

    @Autowired
    CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    JsonMapper jsonMapper;

    @BeforeEach
    void cleanDatabase() {
        notificationRepository.deleteAll();
    }

    @Test
    void mailServerDown_notificationsAreKept_andTheCircuitOpens() throws Exception {
        TransferCompletedEvent event =
                TransferCompletedEvent.create(1L, 2L, new BigDecimal("500.00"), "REF-MAIL-DOWN", null);
        kafkaTemplate.send(EventTopics.TRANSFER_COMPLETED, "1", jsonMapper.writeValueAsString(event)).get();

        // The event is still consumed and stored, even though email cannot be sent
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(notificationsFor(event)).hasSize(2));

        // The failed sending is recorded on the notification
        // (Only the first notification is tried: once the circuit opens, the second one is not even attempted.)
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(notificationsFor(event)).anySatisfy(n -> {
                    assertThat(n.getAttempts()).isGreaterThanOrEqualTo(1);
                    assertThat(n.getLastError()).isNotBlank();
                    assertThat(n.getStatus()).isEqualTo(NotificationStatus.RECORDED);   // kept, not lost
                }));

        // After repeated failures the breaker opens
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(circuitBreakerRegistry.circuitBreaker("email").getState())
                        .isIn(CircuitBreaker.State.OPEN, CircuitBreaker.State.HALF_OPEN));

        // Nothing was marked as sent
        assertThat(notificationsFor(event)).extracting(Notification::getStatus)
                .doesNotContain(NotificationStatus.SENT);
    }

    private List<Notification> notificationsFor(TransferCompletedEvent event) {
        return notificationRepository.findAll().stream()
                .filter(n -> n.getEventId().equals(event.eventId()))
                .toList();
    }
}
