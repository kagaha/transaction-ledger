package com.example.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationStatus;
import com.example.notification.entity.NotificationType;
import com.example.notification.repository.NotificationRepository;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;

/**
 * UNIT TEST of the dispatcher. The email gateway is a mock, so we can make "the mail server" fail.
 * (The retry and the circuit breaker themselves live inside the gateway and are tested in
 * EmailResilienceIntegrationTest.)
 */
@ExtendWith(MockitoExtension.class)
class NotificationDispatcherTest {

    private static final int MAX_ATTEMPTS = 3;

    @Mock
    private NotificationRepository notificationRepository;

    @Mock
    private EmailGateway emailGateway;

    private NotificationDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new NotificationDispatcher(notificationRepository, emailGateway, MAX_ATTEMPTS);
    }

    private Notification notification(String recipient) {
        return new Notification("evt-1", 1L, NotificationType.DEBIT, recipient,
                "subject for " + recipient, "body for " + recipient, NotificationStatus.RECORDED);
    }

    private void pending(Notification... notifications) {
        when(notificationRepository.findTop50ByStatusOrderByIdAsc("RECORDED"))
                .thenReturn(List.of(notifications));
    }

    @Test
    @DisplayName("A successful send marks the notification SENT and saves it")
    void successfulSend() {
        Notification n = notification("a@example.com");
        pending(n);

        dispatcher.dispatchPending();

        verify(emailGateway).send("a@example.com", "subject for a@example.com", "body for a@example.com");
        verify(notificationRepository).save(n);
        assertThat(n.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(n.getSentAt()).isNotNull();
    }

    @Test
    @DisplayName("A failed send keeps the notification RECORDED, counts the attempt and keeps the error")
    void failedSendIsKeptForALaterRound() {
        Notification n = notification("a@example.com");
        pending(n);
        doThrow(new MailSendException("connection refused")).when(emailGateway).send(anyString(), anyString(), anyString());

        dispatcher.dispatchPending();

        assertThat(n.getStatus()).isEqualTo(NotificationStatus.RECORDED);
        assertThat(n.getAttempts()).isEqualTo(1);
        assertThat(n.getLastError()).contains("connection refused");
        verify(notificationRepository).save(n);
    }

    @Test
    @DisplayName("After the maximum number of failed rounds the notification becomes FAILED")
    void becomesFailedAfterMaxAttempts() {
        Notification n = notification("a@example.com");
        pending(n);
        doThrow(new MailSendException("connection refused")).when(emailGateway).send(anyString(), anyString(), anyString());

        for (int round = 0; round < MAX_ATTEMPTS; round++) {
            dispatcher.dispatchPending();
        }

        assertThat(n.getAttempts()).isEqualTo(MAX_ATTEMPTS);
        assertThat(n.getStatus()).isEqualTo(NotificationStatus.FAILED);
    }

    @Test
    @DisplayName("One failing notification does not stop the next one from being sent")
    void oneFailureDoesNotBlockTheNext() {
        Notification bad = notification("bad@example.com");
        Notification good = notification("good@example.com");
        pending(bad, good);
        doThrow(new MailSendException("rejected")).when(emailGateway)
                .send("bad@example.com", "subject for bad@example.com", "body for bad@example.com");
        doNothing().when(emailGateway)
                .send("good@example.com", "subject for good@example.com", "body for good@example.com");

        dispatcher.dispatchPending();

        assertThat(bad.getStatus()).isEqualTo(NotificationStatus.RECORDED);
        assertThat(good.getStatus()).isEqualTo(NotificationStatus.SENT);
    }

    @Test
    @DisplayName("When the circuit is open the round stops, and no attempt is counted against the notification")
    void openCircuitPausesDelivery() {
        Notification first = notification("a@example.com");
        Notification second = notification("b@example.com");
        pending(first, second);
        CallNotPermittedException open =
                CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("email"));
        doThrow(open).when(emailGateway).send(anyString(), anyString(), anyString());

        dispatcher.dispatchPending();

        assertThat(first.getAttempts()).isZero();
        assertThat(first.getStatus()).isEqualTo(NotificationStatus.RECORDED);
        verify(notificationRepository, never()).save(first);
        // it stopped after the first call; the second notification was not even tried
        verify(emailGateway).send("a@example.com", "subject for a@example.com", "body for a@example.com");
        verify(emailGateway, never()).send("b@example.com", "subject for b@example.com", "body for b@example.com");
    }

    @Test
    @DisplayName("Nothing pending means nothing is sent")
    void nothingPending() {
        pending();

        dispatcher.dispatchPending();

        verifyNoInteractions(emailGateway);
    }
}
