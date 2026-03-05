-- Deterministic demo data for local development and tests (LOCAL-02). Loaded only when
-- the local or test profile adds classpath:db/seed to spring.flyway.locations; never in prod.
-- Repeatable migration: Flyway re-applies it when this file changes, so every statement is
-- an idempotent upsert keyed by fixed ids.
--
-- Coverage on purpose: three time zones (Asia/Kolkata has no DST; Europe/London and
-- America/New_York change on different dates), a resource that closes at midnight (1440),
-- a split day with a lunch closure, an inactive resource and one blackout.

INSERT INTO resources (id, name, description, resource_type, location, capacity, amenities, timezone, active,
                       hold_minutes, waitlist_offer_minutes, slot_minutes, min_booking_minutes, max_booking_minutes,
                       booking_horizon_days, cancellation_cutoff_minutes, created_at, updated_at)
VALUES
    ('00000000-0000-7000-8000-000000000001', 'Harbour Room',
     'Bright corner room with a 65-inch display and a wall-to-wall whiteboard.',
     'MEETING_ROOM', 'Bengaluru · Indiranagar · Floor 3', 8,
     ARRAY['display', 'video-conferencing', 'whiteboard'], 'Asia/Kolkata', TRUE,
     10, 30, 15, 30, 240, 60, 0, now(), now()),
    ('00000000-0000-7000-8000-000000000002', 'Lotus Boardroom',
     'Boardroom for up to sixteen with conference audio and catering access.',
     'MEETING_ROOM', 'Bengaluru · Indiranagar · Floor 5', 16,
     ARRAY['display', 'video-conferencing', 'catering', 'step-free-access'], 'Asia/Kolkata', TRUE,
     15, 60, 30, 60, 480, 90, 120, now(), now()),
    ('00000000-0000-7000-8000-000000000003', 'Quiet Desk 12',
     'Dedicated desk in the silent zone with a monitor and a locker.',
     'COWORKING_SPACE', 'Bengaluru · Indiranagar · Floor 2', 1,
     ARRAY['monitor', 'locker', 'quiet-zone'], 'Asia/Kolkata', TRUE,
     10, 30, 30, 60, 600, 30, 0, now(), now()),
    ('00000000-0000-7000-8000-000000000004', 'Thames Room',
     'Six-seat room overlooking the courtyard, with a video bar.',
     'MEETING_ROOM', 'London · Shoreditch · Floor 1', 6,
     ARRAY['display', 'video-conferencing'], 'Europe/London', TRUE,
     10, 30, 15, 30, 240, 60, 60, now(), now()),
    ('00000000-0000-7000-8000-000000000005', 'Court 2 — Badminton',
     'Full-size wooden court with floodlights; rackets available to rent.',
     'SPORTS_FACILITY', 'Bengaluru · Koramangala Sports Club', 4,
     ARRAY['changing-rooms', 'equipment-rental', 'floodlights'], 'Asia/Kolkata', TRUE,
     10, 30, 60, 60, 120, 14, 240, now(), now()),
    ('00000000-0000-7000-8000-000000000006', 'Hudson Studio',
     'Open studio for workshops; open late on weekdays.',
     'COWORKING_SPACE', 'New York · Chelsea · Floor 4', 12,
     ARRAY['projector', 'whiteboard', 'kitchen'], 'America/New_York', TRUE,
     10, 30, 30, 60, 360, 60, 0, now(), now()),
    ('00000000-0000-7000-8000-000000000007', 'Old Annex Room',
     'Closed for refurbishment.',
     'MEETING_ROOM', 'Bengaluru · Indiranagar · Annex', 4,
     ARRAY['whiteboard'], 'Asia/Kolkata', FALSE,
     10, 30, 15, 30, 240, 60, 0, now(), now())
ON CONFLICT (id) DO UPDATE SET
    name = EXCLUDED.name, description = EXCLUDED.description, resource_type = EXCLUDED.resource_type,
    location = EXCLUDED.location, capacity = EXCLUDED.capacity, amenities = EXCLUDED.amenities,
    timezone = EXCLUDED.timezone, active = EXCLUDED.active, hold_minutes = EXCLUDED.hold_minutes,
    waitlist_offer_minutes = EXCLUDED.waitlist_offer_minutes, slot_minutes = EXCLUDED.slot_minutes,
    min_booking_minutes = EXCLUDED.min_booking_minutes, max_booking_minutes = EXCLUDED.max_booking_minutes,
    booking_horizon_days = EXCLUDED.booking_horizon_days,
    cancellation_cutoff_minutes = EXCLUDED.cancellation_cutoff_minutes, updated_at = now();

DELETE FROM resource_operating_hours
WHERE resource_id IN (SELECT id FROM resources WHERE id::text LIKE '00000000-0000-7000-8000-00000000000_');

-- Weekdays 1-5 = Monday-Friday (ISO-8601).
INSERT INTO resource_operating_hours (resource_id, day_of_week, opens_minute, closes_minute)
SELECT r.id, d.day, h.opens, h.closes
FROM (VALUES
          ('00000000-0000-7000-8000-000000000001'::uuid, 1, 5, 480, 1200),  -- 08:00-20:00
          ('00000000-0000-7000-8000-000000000002'::uuid, 1, 5, 480, 1200),
          ('00000000-0000-7000-8000-000000000003'::uuid, 1, 5, 480, 780),   -- 08:00-13:00
          ('00000000-0000-7000-8000-000000000003'::uuid, 1, 5, 840, 1260),  -- 14:00-21:00 (lunch closure)
          ('00000000-0000-7000-8000-000000000004'::uuid, 1, 5, 480, 1080),  -- 08:00-18:00
          ('00000000-0000-7000-8000-000000000005'::uuid, 1, 7, 360, 1320),  -- every day 06:00-22:00
          ('00000000-0000-7000-8000-000000000006'::uuid, 1, 5, 420, 1440),  -- 07:00-24:00
          ('00000000-0000-7000-8000-000000000006'::uuid, 6, 6, 600, 1080),  -- Saturday 10:00-18:00
          ('00000000-0000-7000-8000-000000000007'::uuid, 1, 5, 480, 1080)
     ) AS h(resource_id, first_day, last_day, opens, closes)
JOIN resources r ON r.id = h.resource_id
CROSS JOIN LATERAL generate_series(h.first_day, h.last_day) AS d(day);

INSERT INTO resource_blackouts (id, resource_id, starts_at, ends_at, reason, created_at)
VALUES ('00000000-0000-7000-8000-0000000000b1', '00000000-0000-7000-8000-000000000001',
        '2026-12-24 08:00+05:30', '2026-12-26 20:00+05:30', 'Display replacement', now())
ON CONFLICT (id) DO UPDATE SET
    starts_at = EXCLUDED.starts_at, ends_at = EXCLUDED.ends_at, reason = EXCLUDED.reason;
