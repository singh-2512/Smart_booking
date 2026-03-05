-- Bookable resources, their weekly operating hours and date-specific closures
-- (RES-02..12). Resources are disabled (active = false), never deleted, so bookings can
-- keep referencing them.

CREATE TABLE resources (
    id                          UUID          PRIMARY KEY,
    name                        VARCHAR(120)  NOT NULL,
    description                 VARCHAR(2000) NOT NULL DEFAULT '',
    resource_type               VARCHAR(32)   NOT NULL,
    location                    VARCHAR(200)  NOT NULL,
    capacity                    INTEGER       NOT NULL,
    amenities                   TEXT[]        NOT NULL DEFAULT '{}',
    -- IANA zone id (e.g. Europe/London). Validated by the application against the JDK's
    -- tz database; a CHECK cannot validate it because time zone lookups are not immutable.
    timezone                    VARCHAR(64)   NOT NULL,
    active                      BOOLEAN       NOT NULL DEFAULT TRUE,
    photo_key                   VARCHAR(300),

    -- Booking policy (RES-11). Minutes unless stated otherwise.
    hold_minutes                INTEGER       NOT NULL DEFAULT 10,
    waitlist_offer_minutes      INTEGER       NOT NULL DEFAULT 30,
    slot_minutes                INTEGER       NOT NULL DEFAULT 15,
    min_booking_minutes         INTEGER       NOT NULL DEFAULT 30,
    max_booking_minutes         INTEGER       NOT NULL DEFAULT 240,
    booking_horizon_days        INTEGER       NOT NULL DEFAULT 60,
    cancellation_cutoff_minutes INTEGER       NOT NULL DEFAULT 0,

    created_at                  TIMESTAMPTZ   NOT NULL,
    updated_at                  TIMESTAMPTZ   NOT NULL,
    version                     BIGINT        NOT NULL DEFAULT 0,

    CONSTRAINT resources_type_valid CHECK (resource_type IN ('MEETING_ROOM', 'COWORKING_SPACE', 'SPORTS_FACILITY')),
    CONSTRAINT resources_name_not_blank CHECK (length(btrim(name)) > 0),
    CONSTRAINT resources_location_not_blank CHECK (length(btrim(location)) > 0),
    CONSTRAINT resources_capacity_range CHECK (capacity BETWEEN 1 AND 10000),
    CONSTRAINT resources_hold_range CHECK (hold_minutes BETWEEN 1 AND 60),
    CONSTRAINT resources_offer_range CHECK (waitlist_offer_minutes BETWEEN 5 AND 1440),
    CONSTRAINT resources_slot_valid CHECK (slot_minutes IN (5, 10, 15, 20, 30, 60)),
    CONSTRAINT resources_booking_length_range CHECK (
        min_booking_minutes > 0 AND min_booking_minutes <= max_booking_minutes AND max_booking_minutes <= 1440),
    CONSTRAINT resources_booking_length_aligned CHECK (
        min_booking_minutes % slot_minutes = 0 AND max_booking_minutes % slot_minutes = 0),
    CONSTRAINT resources_horizon_range CHECK (booking_horizon_days BETWEEN 1 AND 365),
    CONSTRAINT resources_cutoff_range CHECK (cancellation_cutoff_minutes BETWEEN 0 AND 10080)
);

-- Catalogue browsing filters on active resources by type; amenity filters use
-- array containment (amenities @> ARRAY[...]), which a GIN index serves.
-- Query-plan evidence and search indexes follow in RES-T005.
CREATE INDEX resources_active_type_idx ON resources (resource_type) WHERE active;
CREATE INDEX resources_amenities_idx ON resources USING gin (amenities);

-- Recurring weekly opening intervals in the resource's own time zone. Stored as minutes
-- after local midnight so that closing at midnight (1440) is representable; several
-- intervals per day are allowed (for example a lunch closure).
CREATE TABLE resource_operating_hours (
    resource_id  UUID     NOT NULL REFERENCES resources (id) ON DELETE CASCADE,
    day_of_week  SMALLINT NOT NULL,
    opens_minute INTEGER  NOT NULL,
    closes_minute INTEGER NOT NULL,

    PRIMARY KEY (resource_id, day_of_week, opens_minute),
    CONSTRAINT operating_hours_day_valid CHECK (day_of_week BETWEEN 1 AND 7), -- ISO-8601: 1 = Monday
    CONSTRAINT operating_hours_range CHECK (
        opens_minute >= 0 AND closes_minute <= 1440 AND opens_minute < closes_minute),
    -- Two intervals of one resource on one weekday may touch ([09:00,12:00) and
    -- [12:00,17:00)) but never overlap.
    CONSTRAINT operating_hours_no_overlap EXCLUDE USING gist (
        resource_id WITH =,
        day_of_week WITH =,
        int4range(opens_minute, closes_minute, '[)') WITH &&)
);

-- Closures and blackout periods (RES-09) as absolute instants, so they are unambiguous
-- across daylight-saving changes. Overlapping blackouts are harmless and allowed.
CREATE TABLE resource_blackouts (
    id          UUID         PRIMARY KEY,
    resource_id UUID         NOT NULL REFERENCES resources (id) ON DELETE CASCADE,
    starts_at   TIMESTAMPTZ  NOT NULL,
    ends_at     TIMESTAMPTZ  NOT NULL,
    reason      VARCHAR(200) NOT NULL DEFAULT '',
    created_at  TIMESTAMPTZ  NOT NULL,

    CONSTRAINT blackouts_range CHECK (starts_at < ends_at)
);

-- Availability asks "which blackouts of resource R overlap [from, to)?".
CREATE INDEX resource_blackouts_period_idx
    ON resource_blackouts USING gist (resource_id, tstzrange(starts_at, ends_at, '[)'));
