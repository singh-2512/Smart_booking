-- Query-plan evidence for the main read paths (RES-15, DB-04).
-- Runs entirely inside one transaction that is ROLLED BACK at the end: it inserts synthetic
-- data, captures EXPLAIN (ANALYZE, BUFFERS) with and without each index, and leaves the
-- database unchanged. Run against the local Compose database:
--   docker compose exec -T postgres psql -U smart_booking -d smart_booking -f - < scripts/query-plans/query-plans.sql
\set ON_ERROR_STOP on
\timing off
BEGIN;

-- 50 000 synthetic resources and 200 000 bookings spread over a year.
INSERT INTO resources (id, name, description, resource_type, location, capacity, amenities, timezone,
                       created_at, updated_at)
SELECT gen_random_uuid(),
       'Room ' || md5(g::text),
       'Synthetic resource number ' || g,
       (ARRAY['MEETING_ROOM','COWORKING_SPACE','SPORTS_FACILITY'])[1 + g % 3],
       'Site ' || (g % 500) || ' · Floor ' || (g % 20),
       1 + g % 40,
       CASE WHEN g % 7 = 0 THEN ARRAY['display','catering'] ELSE ARRAY['display'] END,
       'Etc/UTC', now(), now()
FROM generate_series(1, 50000) AS g;

INSERT INTO users (id, email, display_name, password_hash, role, email_verified_at, created_at, updated_at)
SELECT gen_random_uuid(), 'plan-' || g || '@example.test', 'Plan user', '{noop}x', 'CUSTOMER', now(), now(), now()
FROM generate_series(1, 2000) AS g;

-- Numbered id lists so each booking picks its resource and user with an equality join.
CREATE TEMP TABLE plan_resources ON COMMIT DROP AS
    SELECT id, row_number() OVER (ORDER BY id) - 1 AS rn FROM resources WHERE name LIKE 'Room %';
CREATE TEMP TABLE plan_users ON COMMIT DROP AS
    SELECT id, row_number() OVER (ORDER BY id) - 1 AS rn FROM users WHERE email LIKE 'plan-%';

-- Resource n % 50000 gets bookings at hour n % 8760; the four bookings per resource are 6 200 h
-- apart, so none overlap and the exclusion constraint accepts them all.
INSERT INTO bookings (id, resource_id, user_id, start_at, end_at, status, hold_expires_at, confirmed_at,
                      created_at, updated_at)
SELECT gen_random_uuid(), r.id, u.id,
       date_trunc('hour', now()) + make_interval(hours => (n % 8760)),
       date_trunc('hour', now()) + make_interval(hours => (n % 8760)) + interval '30 minutes',
       'CONFIRMED', now() + interval '10 minutes', now(), now(), now()
FROM generate_series(0, 199999) AS n
JOIN plan_resources r ON r.rn = n % 50000
JOIN plan_users u ON u.rn = n % 2000;

ANALYZE resources;
ANALYZE bookings;

\echo '=== 1. Catalogue text search WITH resources_search_trgm_idx (the query ResourceSearch runs)'
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
SELECT id FROM resources
WHERE active AND (name || ' ' || location || ' ' || description) ILIKE '%3f2a%'
ORDER BY name, id LIMIT 20;

\echo '=== 2. Same search WITHOUT the trigram index (dropped inside this transaction)'
DROP INDEX resources_search_trgm_idx;
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
SELECT id FROM resources
WHERE active AND (name || ' ' || location || ' ' || description) ILIKE '%3f2a%'
ORDER BY name, id LIMIT 20;

\echo '=== 3. My upcoming bookings WITH bookings_user_start_idx'
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
SELECT * FROM bookings
WHERE user_id = (SELECT id FROM users WHERE email = 'plan-42@example.test') AND end_at > now()
ORDER BY start_at LIMIT 20;

\echo '=== 4. Same WITHOUT bookings_user_start_idx'
DROP INDEX bookings_user_start_idx;
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
SELECT * FROM bookings
WHERE user_id = (SELECT id FROM users WHERE email = 'plan-42@example.test') AND end_at > now()
ORDER BY start_at LIMIT 20;

\echo '=== 5. Availability: active bookings of one resource in one week (exclusion-constraint GiST index)'
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
SELECT * FROM bookings
WHERE resource_id = (SELECT id FROM resources WHERE name LIKE 'Room %' ORDER BY id LIMIT 1)
  AND status IN ('HELD', 'CONFIRMED')
  AND tstzrange(start_at, end_at, '[)') && tstzrange(now(), now() + interval '7 days', '[)')
ORDER BY start_at;

\echo '=== 6. Amenity filter (GIN on amenities)'
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)
SELECT count(*) FROM resources WHERE active AND amenities @> ARRAY['catering'];

ROLLBACK;
