-- Waitlist (WAIT-01…12, decision D-04). An entry waits for one exact interval of one
-- resource. When that interval becomes entirely free, the transaction that freed it creates
-- an offer: a HELD booking in the waiter's name (protected by the exclusion constraint like
-- any hold) that expires after the resource's waitlist offer duration.
--   WAITING --promotion--> OFFERED --accept--> ACCEPTED
--      |                      |----decline---> DECLINED   (next waiter is offered)
--      |                      \----expiry----> EXPIRED    (next waiter is offered)
--      |--cancel--> CANCELLED
--      \--interval passed--> EXPIRED
CREATE TABLE waitlist_entries (
    id                 UUID        PRIMARY KEY,
    resource_id        UUID        NOT NULL REFERENCES resources (id) ON DELETE RESTRICT,
    user_id            UUID        NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    start_at           TIMESTAMPTZ NOT NULL,
    end_at             TIMESTAMPTZ NOT NULL,
    status             VARCHAR(16) NOT NULL,
    offered_booking_id UUID        REFERENCES bookings (id) ON DELETE RESTRICT,
    offer_expires_at   TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL,
    updated_at         TIMESTAMPTZ NOT NULL,
    version            BIGINT      NOT NULL DEFAULT 0,

    CONSTRAINT waitlist_interval_valid CHECK (start_at < end_at),
    CONSTRAINT waitlist_status_valid CHECK (
        status IN ('WAITING', 'OFFERED', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'CANCELLED')),
    -- Offer states always point at the offered hold; WAITING never does.
    CONSTRAINT waitlist_offer_consistent CHECK (
        (status = 'WAITING' AND offered_booking_id IS NULL AND offer_expires_at IS NULL)
     OR (status IN ('OFFERED', 'ACCEPTED', 'DECLINED') AND offered_booking_id IS NOT NULL AND offer_expires_at IS NOT NULL)
     OR (status IN ('EXPIRED', 'CANCELLED')))
);

-- One active entry per user, resource and exact interval (WAIT-01).
CREATE UNIQUE INDEX waitlist_one_active_entry_idx
    ON waitlist_entries (user_id, resource_id, start_at, end_at) WHERE status IN ('WAITING', 'OFFERED');
-- FIFO scan of waiters whose interval overlaps a freed one.
CREATE INDEX waitlist_waiting_fifo_idx ON waitlist_entries (resource_id, created_at) WHERE status = 'WAITING';
CREATE INDEX waitlist_user_idx ON waitlist_entries (user_id, created_at DESC);
CREATE UNIQUE INDEX waitlist_offered_booking_idx ON waitlist_entries (offered_booking_id) WHERE offered_booking_id IS NOT NULL;
