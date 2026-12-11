package com.example.notification.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationStatus;
import com.example.notification.repository.NotificationRepository;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * INTEGRATION TEST: event -> Kafka -> notification-service -> a real email arrives.
 * Mailpit is a real SMTP server (it just keeps the mails in an inbox instead of delivering them).
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EmailDeliveryIntegrationTest {

    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:latest")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    static {
        MYSQL.start();
        KAFKA.start();
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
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
    void transferEvent_resultsInTwoRealEmails_andBothNotificationsAreMarkedSent() throws Exception {
        TransferCompletedEvent event =
                TransferCompletedEvent.create(1L, 2L, new BigDecimal("500.00"), "REF-MAIL-1", "Paying rent");
        kafkaTemplate.send(EventTopics.TRANSFER_COMPLETED, "1", jsonMapper.writeValueAsString(event)).get();

        // 1. both notifications are delivered
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            List<Notification> notifications = notificationRepository.findAll().stream()
                    .filter(n -> n.getEventId().equals(event.eventId()))
                    .toList();
            assertThat(notifications).hasSize(2);
            assertThat(notifications).extracting(Notification::getStatus)
                    .containsOnly(NotificationStatus.SENT);
            assertThat(notifications).allSatisfy(n -> assertThat(n.getSentAt()).isNotNull());
        });

        // 2. the mail server really received them
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            String inbox = mailpitMessages();
            assertThat(inbox).contains("Debit alert: 500.00 sent (Ref REF-MAIL-1)");
            assertThat(inbox).contains("Credit alert: 500.00 received (Ref REF-MAIL-1)");
            assertThat(inbox).contains("account-1@example.com");
            assertThat(inbox).contains("account-2@example.com");
        });
    }

    /** Mailpit's own web API: the list of mails it has received, as JSON text. */
    private String mailpitMessages() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + "/api/v1/messages"))
                .GET()
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body();
    }
}
