-- Transactional outbox: events are written here in the SAME database transaction as the business change,
-- and a separate publisher sends them to Kafka afterwards.
CREATE TABLE outbox_events (
                               id            BIGINT        NOT NULL AUTO_INCREMENT,
                               event_id      VARCHAR(36)   NOT NULL,
                               event_type    VARCHAR(100)  NOT NULL,
                               topic         VARCHAR(200)  NOT NULL,
                               message_key   VARCHAR(100)  NOT NULL,
                               payload       VARCHAR(4000) NOT NULL,
                               created_at    TIMESTAMP(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                               published_at  TIMESTAMP(6)  NULL,

                               CONSTRAINT pk_outbox_events PRIMARY KEY (id),
                               CONSTRAINT uk_outbox_event_id UNIQUE (event_id)
);

-- The publisher repeatedly asks for "oldest events not yet published"
CREATE INDEX idx_outbox_unpublished ON outbox_events (published_at, id);
