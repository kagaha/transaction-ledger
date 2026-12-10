package com.example.notification.service;

import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.Notification;
import com.example.notification.entity.NotificationStatus;
import com.example.notification.entity.NotificationType;
import com.example.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository notificationRepository;
    private final NotificationMessageBuilder messageBuilder;

    public NotificationService(NotificationRepository notificationRepository,
                               NotificationMessageBuilder messageBuilder) {
        this.notificationRepository = notificationRepository;
        this.messageBuilder = messageBuilder;
    }

    /**
     * Creates the DEBIT and CREDIT notifications for one event.
     * Safe to call twice with the same event: the second call creates nothing.
     *
     * @return how many notifications were newly created (0 for a duplicate event, otherwise 2)
     */
    @Transactional
    public int process(TransferCompletedEvent event) {
        int created = 0;
        created += createIfNew(event, NotificationType.DEBIT);
        created += createIfNew(event, NotificationType.CREDIT);
        return created;
    }

    private int createIfNew(TransferCompletedEvent event, NotificationType type) {
        NotificationMessageBuilder.BuiltMessage message = messageBuilder.build(event, type);

        if (notificationRepository.existsByEventIdAndAccountId(event.eventId(), message.accountId())) {
            log.info("Duplicate event {} for account {} ignored", event.eventId(), message.accountId());
            return 0;
        }

        notificationRepository.save(new Notification(
                event.eventId(),
                message.accountId(),
                type,
                message.recipient(),
                message.subject(),
                message.body(),
                NotificationStatus.RECORDED));

        // For now the "channel" is the log. Email is added in a later step.
        log.info("NOTIFICATION [{}] to={} subject=\"{}\"", type, message.recipient(), message.subject());
        return 1;
    }
}
