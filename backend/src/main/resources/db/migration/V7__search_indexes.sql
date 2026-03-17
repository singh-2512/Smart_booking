-- Catalogue free-text search (RES-13, RES-15). ResourceSearch filters with
-- `name ILIKE '%term%' OR location ILIKE '%term%' OR description ILIKE '%term%'`; a leading
-- wildcard cannot use a B-tree, so each column gets a trigram GIN index and PostgreSQL can
-- combine them with a BitmapOr. Evidence: docs/query-plans.md (scripts/query-plans/).
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX resources_name_trgm_idx ON resources USING gin (name gin_trgm_ops);
CREATE INDEX resources_location_trgm_idx ON resources USING gin (location gin_trgm_ops);
CREATE INDEX resources_description_trgm_idx ON resources USING gin (description gin_trgm_ops);
