-- Tracks the sending of each notification.
ALTER TABLE notifications
    ADD COLUMN attempts   INT          NOT NULL DEFAULT 0,
    ADD COLUMN last_error VARCHAR(500) NULL,
    ADD COLUMN sent_at    DATETIME(6)  NULL;

-- The dispatcher repeatedly asks for "the oldest RECORDED notifications"
CREATE INDEX idx_notifications_status_id ON notifications (status, id);
