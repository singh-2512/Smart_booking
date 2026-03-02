-- Baseline for the Smart Booking schema.
-- btree_gist lets a GiST exclusion constraint combine equality on a scalar column
-- (resource_id WITH =) with range overlap (tstzrange WITH &&). The booking
-- non-overlap constraint (CONC-01) depends on it.
CREATE EXTENSION IF NOT EXISTS btree_gist;
