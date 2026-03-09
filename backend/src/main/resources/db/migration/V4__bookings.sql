-- Reservations and the database-enforced no-overlap guarantee (CONC-01, CONC-02, BOOK-01,
-- BOOK-05, BOOK-06, BOOK-07). Intervals are half-open [start_at, end_at): 14:00-15:00 and
-- 15:00-16:00 do not overlap.

CREATE TABLE bookings (
    id              UUID        PRIMARY KEY,
    resource_id     UUID        NOT NULL REFERENCES resources (id) ON DELETE RESTRICT,
    user_id         UUID        NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    start_at        TIMESTAMPTZ NOT NULL,
    end_at          TIMESTAMPTZ NOT NULL,
    status          VARCHAR(16) NOT NULL,
    hold_expires_at TIMESTAMPTZ NOT NULL,
    confirmed_at    TIMESTAMPTZ,
    cancelled_at    TIMESTAMPTZ,
    cancelled_by    UUID        REFERENCES users (id) ON DELETE RESTRICT,
    expired_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,

    CONSTRAINT bookings_interval_valid CHECK (start_at < end_at),
    CONSTRAINT bookings_status_valid CHECK (status IN ('HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED')),
    -- Each status carries exactly the timestamps that describe how it was reached.
    CONSTRAINT bookings_status_timestamps CHECK (
        (status = 'HELD'      AND confirmed_at IS NULL     AND cancelled_at IS NULL     AND expired_at IS NULL)
     OR (status = 'CONFIRMED' AND confirmed_at IS NOT NULL AND cancelled_at IS NULL     AND expired_at IS NULL)
     OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND expired_at IS NULL)
     OR (status = 'EXPIRED'   AND expired_at IS NOT NULL   AND confirmed_at IS NULL     AND cancelled_at IS NULL)),

    -- The final guarantee: two active (HELD or CONFIRMED) bookings of one resource can never
    -- overlap, whatever the application does and however many transactions run at once.
    -- Cancelled and expired rows are outside the predicate and stop blocking immediately.
    CONSTRAINT no_overlapping_active_bookings EXCLUDE USING gist (
        resource_id WITH =,
        tstzrange(start_at, end_at, '[)') WITH &&
    ) WHERE (status IN ('HELD', 'CONFIRMED'))
);

-- "My bookings", newest first.
CREATE INDEX bookings_user_start_idx ON bookings (user_id, start_at DESC);
-- Hold-expiry worker: due holds only.
CREATE INDEX bookings_due_holds_idx ON bookings (hold_expires_at) WHERE status = 'HELD';
-- Administrator oversight and availability reads per resource and time.
CREATE INDEX bookings_resource_start_idx ON bookings (resource_id, start_at);

-- Lifecycle guard (BOOK-07). The service layer enforces the same rules; this trigger makes
-- them hold for every writer, including scripts and future code paths.
--   HELD      -> CONFIRMED | CANCELLED | EXPIRED
--   CONFIRMED -> CANCELLED
--   CANCELLED, EXPIRED are final.
-- A booking's resource, owner and interval never change after creation.
CREATE FUNCTION bookings_guard_update() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.resource_id <> OLD.resource_id OR NEW.user_id <> OLD.user_id
       OR NEW.start_at <> OLD.start_at OR NEW.end_at <> OLD.end_at THEN
        RAISE EXCEPTION 'booking % : resource, owner and interval are immutable', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'bookings_immutable_fields';
    END IF;
    IF NEW.status <> OLD.status AND NOT (
           (OLD.status = 'HELD' AND NEW.status IN ('CONFIRMED', 'CANCELLED', 'EXPIRED'))
        OR (OLD.status = 'CONFIRMED' AND NEW.status = 'CANCELLED')) THEN
        RAISE EXCEPTION 'booking % : transition % -> % is not allowed', OLD.id, OLD.status, NEW.status
            USING ERRCODE = 'check_violation', CONSTRAINT = 'bookings_status_transition';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER bookings_guard_update
    BEFORE UPDATE ON bookings
    FOR EACH ROW EXECUTE FUNCTION bookings_guard_update();
