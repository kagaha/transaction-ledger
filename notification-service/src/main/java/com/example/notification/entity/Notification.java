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

    private static final int MAX_ERROR_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, updatable = false, length = 64)
    private String eventId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    // type and status are stored as plain text columns; the enums are only used in Java code.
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

    /** How many sending rounds have failed so far. */
    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", length = MAX_ERROR_LENGTH)
    private String lastError;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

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

    /** The email was accepted by the mail server. */
    public void markSent(LocalDateTime when) {
        this.status = NotificationStatus.SENT.name();
        this.sentAt = when;
        this.lastError = null;
    }

    /**
     * A sending round failed. The notification stays RECORDED so it is tried again,
     * until maxAttempts is reached; then it becomes FAILED and is left alone.
     */
    public void recordFailure(String error, int maxAttempts) {
        this.attempts++;
        this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
        if (this.attempts >= maxAttempts) {
            this.status = NotificationStatus.FAILED.name();
        }
    }

    public Long getId() { return id; }

    public String getEventId() { return eventId; }

    public Long getAccountId() { return accountId; }

    public NotificationType getType() { return NotificationType.valueOf(type); }

    public String getRecipient() { return recipient; }

    public String getSubject() { return subject; }

    public String getBody() { return body; }

    public NotificationStatus getStatus() { return NotificationStatus.valueOf(status); }

    public int getAttempts() { return attempts; }

    public String getLastError() { return lastError; }

    public LocalDateTime getSentAt() { return sentAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}
