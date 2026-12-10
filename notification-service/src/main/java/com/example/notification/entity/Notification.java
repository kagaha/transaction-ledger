package com.example.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** A notification for one account, created from one event. */
@Entity
@Table(name = "notifications")
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, updatable = false, length = 64)
    private String eventId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    // type and status are stored as plain text columns; the enums below are only used in Java code.
    // This avoids Hibernate expecting a MySQL ENUM column when it validates the schema.
    @Column(name = "type", nullable = false, updatable = false, length = 10)
    private String type;

    @Column(nullable = false, updatable = false)
    private String recipient;

    @Column(nullable = false, updatable = false)
    private String subject;

    @Column(nullable = false, updatable = false, length = 2000)
    private String body;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    // filled by the database default
    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;

    protected Notification() {
        // required by JPA
    }

    public Notification(String eventId, Long accountId, NotificationType type,
                        String recipient, String subject, String body, NotificationStatus status) {
        this.eventId = eventId;
        this.accountId = accountId;
        this.type = type.name();
        this.recipient = recipient;
        this.subject = subject;
        this.body = body;
        this.status = status.name();
    }

    public Long getId() { return id; }

    public String getEventId() { return eventId; }

    public Long getAccountId() { return accountId; }

    public NotificationType getType() { return NotificationType.valueOf(type); }

    public String getRecipient() { return recipient; }

    public String getSubject() { return subject; }

    public String getBody() { return body; }

    public NotificationStatus getStatus() { return NotificationStatus.valueOf(status); }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
