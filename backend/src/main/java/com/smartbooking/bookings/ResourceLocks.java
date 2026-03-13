package com.smartbooking.bookings;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Serialises booking <em>writes</em> per resource with a transaction-scoped PostgreSQL
 * advisory lock (released automatically at commit or rollback).
 *
 * <p>Why: concurrent inserts into an exclusion constraint can deadlock. Each insert adds its
 * index entry and then checks for conflicts; two inserts doing so at the same moment each
 * find the other's uncommitted row and wait for it. PostgreSQL aborts one after
 * {@code deadlock_timeout} (1 s), and under load those stalled transactions exhaust the
 * connection pool (observed in {@code ConcurrencyIntegrationTest}: 62 deadlocks and pool
 * time-outs with 100 contenders). With this lock, contenders for one resource queue and each
 * loser fails fast on the committed winner's row with a clean 409.
 *
 * <p>Rules: every transaction that inserts, expires or cancels bookings of a resource takes
 * this lock <b>before</b> any row lock on that resource's bookings, so lock order is the same
 * everywhere and cannot deadlock. Reads never take it. The exclusion constraint remains the
 * correctness guarantee; this lock only removes the deadlock-and-retry behaviour.
 */
@Component
public class ResourceLocks {

    /** Advisory-lock namespace (first key) for booking writes, so other future uses cannot collide. */
    static final int BOOKING_WRITES = 0x5B0001;

    private final JdbcTemplate jdbc;

    public ResourceLocks(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForBookingWrites(UUID resourceId) {
        // Two resources hashing to the same int only share a queue; correctness is unaffected.
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(?, ?)::text", String.class, BOOKING_WRITES,
                resourceId.hashCode());
    }
}
