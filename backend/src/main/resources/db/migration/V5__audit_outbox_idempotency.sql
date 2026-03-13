-- Audit trail (AUDIT-01..08), transactional outbox (OUTBOX-01..03) and idempotency
-- records (IDEM-01..09). All three are written in the same transaction as the business
-- change they belong to.

-- ---------------------------------------------------------------------------------------
-- Audit trail. Append-only for the application: an UPDATE trigger rejects changes; DELETE
-- is reserved for the retention job. actor_id deliberately has no foreign key: an audit
-- record must survive the deletion of the account it mentions.
CREATE TABLE audit_events (
    id             UUID         PRIMARY KEY,
    occurred_at    TIMESTAMPTZ  NOT NULL,
    actor_id       UUID,
    action         VARCHAR(64)  NOT NULL,
    entity_type    VARCHAR(32)  NOT NULL,
    entity_id      UUID,
    correlation_id VARCHAR(64),
    metadata       JSONB        NOT NULL DEFAULT '{}',

    CONSTRAINT audit_metadata_is_object CHECK (jsonb_typeof(metadata) = 'object')
);

CREATE INDEX audit_events_entity_idx ON audit_events (entity_type, entity_id, occurred_at);
CREATE INDEX audit_events_actor_idx ON audit_events (actor_id, occurred_at);
CREATE INDEX audit_events_time_idx ON audit_events (occurred_at);

CREATE FUNCTION audit_events_reject_update() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'audit_events_append_only';
END;
$$;

CREATE TRIGGER audit_events_append_only
    BEFORE UPDATE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION audit_events_reject_update();

-- ---------------------------------------------------------------------------------------
-- Transactional outbox. A row is inserted in the business transaction; the relay
-- (worker, OUTBOX-T002) claims due rows with a lease, publishes to SQS and marks them.
--   PENDING --claim--> IN_FLIGHT --published--> PUBLISHED
--                         |  \--error--> PENDING (attempts+1, available_at = backoff)
--                         |  \--too many attempts--> FAILED
--                         \--lease expired (worker crashed)--> claimable again
CREATE TABLE outbox_events (
    id               UUID          PRIMARY KEY,
    aggregate_type   VARCHAR(32)   NOT NULL,
    aggregate_id     UUID          NOT NULL,
    event_type       VARCHAR(64)   NOT NULL,
    payload          JSONB         NOT NULL,
    correlation_id   VARCHAR(64),
    trace_context    VARCHAR(128),
    status           VARCHAR(16)   NOT NULL DEFAULT 'PENDING',
    attempts         INTEGER       NOT NULL DEFAULT 0,
    available_at     TIMESTAMPTZ   NOT NULL,
    lease_expires_at TIMESTAMPTZ,
    leased_by        VARCHAR(100),
    published_at     TIMESTAMPTZ,
    last_error       VARCHAR(1000),
    created_at       TIMESTAMPTZ   NOT NULL,

    CONSTRAINT outbox_status_valid CHECK (status IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED', 'FAILED')),
    CONSTRAINT outbox_payload_is_object CHECK (jsonb_typeof(payload) = 'object'),
    CONSTRAINT outbox_attempts_non_negative CHECK (attempts >= 0),
    CONSTRAINT outbox_lease_consistent CHECK (
        (status = 'IN_FLIGHT') = (lease_expires_at IS NOT NULL AND leased_by IS NOT NULL)),
    CONSTRAINT outbox_published_consistent CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL))
);

-- Relay polling: due pending rows in order, and stale leases to recover.
CREATE INDEX outbox_events_due_idx ON outbox_events (available_at) WHERE status = 'PENDING';
CREATE INDEX outbox_events_stale_lease_idx ON outbox_events (lease_expires_at) WHERE status = 'IN_FLIGHT';
CREATE INDEX outbox_events_aggregate_idx ON outbox_events (aggregate_type, aggregate_id, created_at);

-- ---------------------------------------------------------------------------------------
-- Idempotency records. One row per (user, operation, key). The row is inserted inside the
-- business transaction, before the operation runs, and completed with the response in that
-- same transaction:
--   * a concurrent request with the same key blocks on the unique index until the first
--     transaction ends, then reads the committed response (or retries if it rolled back);
--   * if the operation fails, the row rolls back with it, so no row is ever left half done.
-- response_status/response_body are therefore NULL only inside the uncommitted transaction.
CREATE TABLE idempotency_records (
    id              UUID         PRIMARY KEY,
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    operation       VARCHAR(64)  NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash    CHAR(64)     NOT NULL,
    response_status INTEGER,
    response_body   JSONB,
    created_at      TIMESTAMPTZ  NOT NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,

    CONSTRAINT idempotency_scope_unique UNIQUE (user_id, operation, idempotency_key),
    CONSTRAINT idempotency_expiry_after_creation CHECK (expires_at > created_at)
);

CREATE INDEX idempotency_records_expiry_idx ON idempotency_records (expires_at);
