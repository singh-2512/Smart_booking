-- Replaces the three per-column trigram indexes from V7 (RES-15). Measured with
-- scripts/query-plans/query-plans.sql on 50 000 resources: PostgreSQL did not combine them
-- with a BitmapOr for `name ILIKE x OR location ILIKE x OR description ILIKE x` and fell back
-- to a full scan (~130 ms), even with seq scans disabled. One trigram index on the exact
-- expression the query searches is used directly. ResourceSearch must use the same expression.
DROP INDEX resources_name_trgm_idx;
DROP INDEX resources_location_trgm_idx;
DROP INDEX resources_description_trgm_idx;

CREATE INDEX resources_search_trgm_idx
    ON resources USING gin ((name || ' ' || location || ' ' || description) gin_trgm_ops);
