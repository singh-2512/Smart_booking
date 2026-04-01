package com.smartbooking.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.WorkerIntegrationTest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Retention clean-up (IDEM-07): expired idempotency records and old published outbox rows only. */
class MaintenanceJobIntegrationTest extends WorkerIntegrationTest {

    @Autowired
    MaintenanceJob job;

    @Autowired
    Clock clock;

    @Test
    void deletesOnlyExpiredIdempotencyRecordsAndOldPublishedEvents() {
        UUID user = insertUser(uniqueEmail(), true);
        UUID expiredRecord = idempotencyRecord(user, Duration.ofHours(-25), Duration.ofHours(-1));
        UUID liveRecord = idempotencyRecord(user, Duration.ofHours(-1), Duration.ofHours(23));
        UUID oldPublished = outboxRow("PUBLISHED", Duration.ofDays(-8));
        UUID recentPublished = outboxRow("PUBLISHED", Duration.ofDays(-1));
        UUID oldFailed = outboxRow("FAILED", Duration.ofDays(-30));
        UUID oldPending = outboxRow("PENDING", Duration.ofDays(-30));

        assertThat(job.run()).isGreaterThanOrEqualTo(2);

        assertThat(exists("idempotency_records", expiredRecord)).isFalse();
        assertThat(exists("idempotency_records", liveRecord)).isTrue();
        assertThat(exists("outbox_events", oldPublished)).isFalse();
        assertThat(exists("outbox_events", recentPublished)).isTrue();
        assertThat(exists("outbox_events", oldFailed)).isTrue();
        assertThat(exists("outbox_events", oldPending)).isTrue();
        // Keep the pending row from being published by other tests' relay runs.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE id = ANY(?)",
                (Object) List.of(oldPending, oldFailed, recentPublished).toArray(UUID[]::new));
    }

    private UUID idempotencyRecord(UUID user, Duration createdOffset, Duration expiresOffset) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO idempotency_records (id, user_id, operation, idempotency_key, request_hash, response_status,
                                                 response_body, created_at, expires_at)
                VALUES (?, ?, 'bookings.hold', ?, ?, 201, '{}'::jsonb, ?, ?)""", id, user, id.toString(), "0".repeat(64),
                Timestamp.from(clock.instant().plus(createdOffset)), Timestamp.from(clock.instant().plus(expiresOffset)));
        return id;
    }

    private UUID outboxRow(String status, Duration age) {
        UUID id = UUID.randomUUID();
        Timestamp at = Timestamp.from(clock.instant().plus(age));
        jdbcTemplate.update("""
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, status, attempts,
                                           available_at, published_at, created_at)
                VALUES (?, 'booking', ?, 'booking.held', '{}'::jsonb, ?, 1, ?, ?, ?)""", id, UUID.randomUUID(), status,
                at, status.equals("PUBLISHED") ? at : null, at);
        return id;
    }

    private boolean exists(String table, UUID id) {
        Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM " + table + " WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }
}
