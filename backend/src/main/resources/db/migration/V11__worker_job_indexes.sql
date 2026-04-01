-- ---------------------------------------------------------------------------------------
-- Indexes for the worker's periodic jobs (BOOK-T005, DB-04). Due holds already have
-- bookings_due_holds_idx (V4) and expired idempotency records idempotency_records_expiry_idx (V5).
-- ---------------------------------------------------------------------------------------

-- Waiting entries whose interval has started (expired by the worker).
CREATE INDEX waitlist_waiting_start_idx ON waitlist_entries (start_at) WHERE status = 'WAITING';

-- Published outbox rows past their retention period (deleted by the worker).
CREATE INDEX outbox_events_published_idx ON outbox_events (published_at) WHERE status = 'PUBLISHED';
