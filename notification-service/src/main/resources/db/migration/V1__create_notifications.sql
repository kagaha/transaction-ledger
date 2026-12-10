-- One row per notification. A transfer produces two: a DEBIT for the sender and a CREDIT for the receiver.
CREATE TABLE notifications (
    id         BIGINT        NOT NULL AUTO_INCREMENT,
    event_id   VARCHAR(64)   NOT NULL,
    account_id BIGINT        NOT NULL,
    type       VARCHAR(10)   NOT NULL,
    recipient  VARCHAR(255)  NOT NULL,
    subject    VARCHAR(255)  NOT NULL,
    body       VARCHAR(2000) NOT NULL,
    status     VARCHAR(20)   NOT NULL,
    created_at DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    -- Kafka can deliver a message twice. This constraint makes a duplicate impossible to store.
    CONSTRAINT uq_notifications_event_account UNIQUE (event_id, account_id),
    CONSTRAINT chk_notifications_type   CHECK (type IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_notifications_status CHECK (status IN ('RECORDED', 'SENT', 'FAILED'))
);
