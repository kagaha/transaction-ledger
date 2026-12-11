package com.example.notification.service;

import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationStatus;
import com.example.notification.repository.NotificationRepository;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Sends the emails for notifications that were recorded but not delivered yet.
 *
 * Why a separate step instead of sending inside the Kafka listener?
 *  - A slow or broken mail server never blocks Kafka consumption.
 *  - The notification is already safely stored, so a failure loses nothing: it simply stays RECORDED
 *    and is picked up again on the next round.
 *
 * It deliberately does NOT run inside a database transaction, so no database connection is held while
 * waiting for the mail server.
 */
@Component
@ConditionalOnProperty(name = "notification.dispatcher.enabled", havingValue = "true", matchIfMissing = true)
public class NotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    private final NotificationRepository notificationRepository;
    private final EmailGateway emailGateway;
    private final int maxAttempts;

    public NotificationDispatcher(NotificationRepository notificationRepository,
                                  EmailGateway emailGateway,
                                  @Value("${notification.dispatcher.max-attempts:5}") int maxAttempts) {
        this.notificationRepository = notificationRepository;
        this.emailGateway = emailGateway;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${notification.dispatcher.fixed-delay-ms:2000}")
    public void dispatchPending() {
        List<Notification> pending =
                notificationRepository.findTop50ByStatusOrderByIdAsc(NotificationStatus.RECORDED.name());

        for (Notification notification : pending) {
            try {
                emailGateway.send(notification.getRecipient(), notification.getSubject(), notification.getBody());
                notification.markSent(LocalDateTime.now());
                notificationRepository.save(notification);
                log.info("Email sent to {} (notification {})", notification.getRecipient(), notification.getId());

            } catch (CallNotPermittedException e) {
                // The circuit breaker is open: the mail server is known to be down.
                // Stop this round without touching the attempt counters. A later round tries again.
                log.warn("Mail circuit is open, pausing email delivery");
                return;

            } catch (Exception e) {
                notification.recordFailure(e.getMessage(), maxAttempts);
                notificationRepository.save(notification);
                log.warn("Email to {} failed (attempt {} of {}): {}",
                        notification.getRecipient(), notification.getAttempts(), maxAttempts, e.getMessage());
            }
        }
    }
}
