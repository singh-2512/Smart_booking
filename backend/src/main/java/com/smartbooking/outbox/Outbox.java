package com.smartbooking.outbox;

import com.smartbooking.observability.CorrelationIdFilter;
import com.smartbooking.observability.TracePropagation;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transactional outbox writer (OUTBOX-01). An event row is inserted in the same transaction
 * as the business change, so either both commit or neither does — no event is lost because a
 * broker call failed after the commit, and no event is sent for a change that rolled back.
 * Publication to SQS happens later and at least once (relay, OUTBOX-T002).
 *
 * <p>Payloads carry identifiers and non-sensitive fields only (OUTBOX-08).
 */
@Component
public class Outbox {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final Clock clock;
    private final TracePropagation tracing;

    public Outbox(JdbcTemplate jdbc, JsonMapper json, Clock clock, TracePropagation tracing) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.tracing = tracing;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID enqueue(String eventType, String aggregateType, UUID aggregateId, Map<String, ?> payload) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("""
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, correlation_id,
                                           trace_context, status, attempts, available_at, created_at)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, 'PENDING', 0, ?, ?)
                """, id, aggregateType, aggregateId, eventType, json.writeValueAsString(payload),
                CorrelationIdFilter.current(), tracing.currentTraceparent(), now, now);
        return id;
    }

    /** ISO-8601 string for payloads, so consumers never depend on a number format. */
    public static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
