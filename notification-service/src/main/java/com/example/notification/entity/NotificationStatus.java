package com.example.notification.entity;

public enum NotificationStatus {
    /** Saved (and logged). Nothing has been delivered to a real channel yet. */
    RECORDED,
    /** Delivered, for example by email. Used from the email step onwards. */
    SENT,
    /** Delivery was attempted and failed. */
    FAILED
}
