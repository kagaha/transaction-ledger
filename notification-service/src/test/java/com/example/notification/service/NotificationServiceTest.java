package com.example.notification.service;

import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationStatus;
import com.example.notification.entity.NotificationType;
import com.example.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private NotificationRepository notificationRepository;

    private NotificationService notificationService;

    private final TransferCompletedEvent event = new TransferCompletedEvent(
            "evt-1", 1, Instant.parse("2026-12-10T07:15:30Z"),
            1L, 2L, new BigDecimal("500.00"), "REF-103", "Rent");

    @BeforeEach
    void setUp() {
        // The real message builder is used: it is simple and has no dependencies.
        notificationService = new NotificationService(
                notificationRepository, new NotificationMessageBuilder("Asia/Kolkata"));
    }

    @Test
    @DisplayName("A new event creates a DEBIT for the sender and a CREDIT for the receiver")
    void newEventCreatesTwoNotifications() {
        int created = notificationService.process(event);

        assertThat(created).isEqualTo(2);

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository, times(2)).save(captor.capture());
        List<Notification> saved = captor.getAllValues();

        assertThat(saved).extracting(Notification::getType)
                .containsExactly(NotificationType.DEBIT, NotificationType.CREDIT);
        assertThat(saved).extracting(Notification::getAccountId).containsExactly(1L, 2L);
        assertThat(saved).extracting(Notification::getEventId).containsOnly("evt-1");
        assertThat(saved).extracting(Notification::getStatus).containsOnly(NotificationStatus.RECORDED);
    }

    @Test
    @DisplayName("The same event processed again creates nothing")
    void duplicateEventIsIgnored() {
        when(notificationRepository.existsByEventIdAndAccountId("evt-1", 1L)).thenReturn(true);
        when(notificationRepository.existsByEventIdAndAccountId("evt-1", 2L)).thenReturn(true);

        int created = notificationService.process(event);

        assertThat(created).isZero();
        verify(notificationRepository, never()).save(any());
    }

    @Test
    @DisplayName("If only one notification exists already, only the missing one is created")
    void onlyMissingNotificationIsCreated() {
        when(notificationRepository.existsByEventIdAndAccountId("evt-1", 1L)).thenReturn(true);
        when(notificationRepository.existsByEventIdAndAccountId("evt-1", 2L)).thenReturn(false);

        int created = notificationService.process(event);

        assertThat(created).isEqualTo(1);
        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo(NotificationType.CREDIT);
        assertThat(captor.getValue().getAccountId()).isEqualTo(2L);
    }
}
