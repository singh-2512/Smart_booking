-- ---------------------------------------------------------------------------------------
-- Notification deliveries (OUTBOX-04, OUTBOX-06, DB-01). One row per (outbox event, channel):
-- the unique constraint is the consumer's deduplication key, because SQS delivers at least
-- once and the relay may publish an event twice (OUTBOX-03).
--
-- The consumer locks the row (FOR UPDATE SKIP LOCKED) for the duration of the send, so two
-- copies of one event received at the same time cannot both send. SENT and SKIPPED are final;
-- FAILED is retried when SQS redelivers the message, until it moves to the dead-letter queue.
--
-- No foreign key to outbox_events: delivered outbox rows may be archived independently.
-- The recipient is referenced by id only; the address is read from users when sending.
-- ---------------------------------------------------------------------------------------
CREATE TABLE notification_deliveries (
    id                  UUID          PRIMARY KEY,
    event_id            UUID          NOT NULL,
    event_type          VARCHAR(64)   NOT NULL,
    channel             VARCHAR(16)   NOT NULL,
    template            VARCHAR(64)   NOT NULL,
    recipient_user_id   UUID          REFERENCES users (id) ON DELETE SET NULL,
    status              VARCHAR(16)   NOT NULL,
    attempts            INTEGER       NOT NULL DEFAULT 0,
    provider_message_id VARCHAR(255),
    last_error          VARCHAR(1000),
    created_at          TIMESTAMPTZ   NOT NULL,
    updated_at          TIMESTAMPTZ   NOT NULL,
    sent_at             TIMESTAMPTZ,

    CONSTRAINT notification_deliveries_event_channel_unique UNIQUE (event_id, channel),
    CONSTRAINT notification_channel_valid CHECK (channel IN ('EMAIL')),
    CONSTRAINT notification_status_valid CHECK (status IN ('PENDING', 'SENT', 'SKIPPED', 'FAILED')),
    CONSTRAINT notification_attempts_non_negative CHECK (attempts >= 0),
    CONSTRAINT notification_sent_consistent CHECK ((status = 'SENT') = (sent_at IS NOT NULL))
);

-- "What did we send this user?" (support, audits).
CREATE INDEX notification_deliveries_recipient_idx ON notification_deliveries (recipient_user_id, created_at);
-- Operational view of deliveries that are still failing.
CREATE INDEX notification_deliveries_failed_idx ON notification_deliveries (updated_at) WHERE status = 'FAILED';
