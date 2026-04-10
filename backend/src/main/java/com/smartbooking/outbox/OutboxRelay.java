package com.smartbooking.outbox;

import com.smartbooking.config.WorkerProcess;
import com.smartbooking.messaging.EventEnvelope;
import com.smartbooking.observability.CorrelationIdFilter;
import com.smartbooking.observability.TracePropagation;
import com.smartbooking.worker.WorkerIdentity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Moves committed outbox events to SQS (OUTBOX-02, OUTBOX-03, OUTBOX-07).
 *
 * <ol>
 *   <li><b>Claim.</b> One statement selects due rows — {@code PENDING} and due, or {@code IN_FLIGHT}
 *       with an expired lease — with {@code FOR UPDATE SKIP LOCKED}, and marks them {@code IN_FLIGHT}
 *       with this worker's lease. Concurrent relays never claim the same row; a crashed relay's rows
 *       become claimable when its lease runs out.</li>
 *   <li><b>Publish</b> each claimed row, outside any database transaction (no connection is held
 *       while waiting for SQS).</li>
 *   <li><b>Record</b> the outcome, but only while this worker still holds the lease: success →
 *       {@code PUBLISHED}; failure → back to {@code PENDING} with exponential backoff, or
 *       {@code FAILED} after {@code max-attempts} for an operator to inspect.</li>
 * </ol>
 *
 * <p>Publishing and recording are two operations, so an event can be published twice: if the
 * relay dies after SQS accepted the message but before the row is marked, the lease expires and
 * the event is sent again. Delivery is at-least-once; consumers deduplicate on the event id.
 * SQS standard queues do not preserve order, so consumers must not rely on it either.
 */
@Component
@WorkerProcess
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    /** Bounds one poll so a large backlog cannot starve the other scheduled jobs. */
    private static final int MAX_BATCHES_PER_POLL = 20;
    private static final Duration BACKLOG_REFRESH = Duration.ofSeconds(10);
    private static final int MAX_ERROR_LENGTH = 1000;

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final EventPublisher publisher;
    private final OutboxProperties properties;
    private final Clock clock;
    private final TracePropagation tracing;
    private final String owner;

    private final Counter published;
    private final Counter failures;
    private final Counter parked;
    private final Counter leasesLost;
    private final Timer publishDelay;
    private final AtomicLong backlog = new AtomicLong();
    private volatile Instant backlogCheckedAt = Instant.EPOCH;

    @Autowired
    public OutboxRelay(JdbcTemplate jdbc, JsonMapper json, EventPublisher publisher, OutboxProperties properties,
            Clock clock, MeterRegistry meters, TracePropagation tracing, WorkerIdentity identity) {
        this(jdbc, json, publisher, properties, clock, meters, tracing, identity.id());
    }

    OutboxRelay(JdbcTemplate jdbc, JsonMapper json, EventPublisher publisher, OutboxProperties properties,
            Clock clock, MeterRegistry meters, TracePropagation tracing, String owner) {
        this.jdbc = jdbc;
        this.json = json;
        this.publisher = publisher;
        this.properties = properties;
        this.clock = clock;
        this.tracing = tracing;
        this.owner = owner;
        this.published = Counter.builder("outbox.published").description("Outbox events accepted by SQS")
                .register(meters);
        this.failures = Counter.builder("outbox.publish.failures").description("Failed publication attempts")
                .register(meters);
        this.parked = Counter.builder("outbox.parked")
                .description("Events moved to FAILED after the last attempt").register(meters);
        this.leasesLost = Counter.builder("outbox.leases.lost")
                .description("Results discarded because another relay had taken over the lease").register(meters);
        this.publishDelay = Timer.builder("outbox.publish.delay")
                .description("Time from the business commit to SQS acceptance").register(meters);
        Gauge.builder("outbox.backlog", backlog, AtomicLong::get)
                .description("PENDING and IN_FLIGHT outbox rows (refreshed every 10 s)").register(meters);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval}")
    public void poll() {
        try {
            drain();
            refreshBacklog();
        } catch (DataAccessException e) {
            // Database unavailable: try again on the next poll; readiness reports the outage.
            log.warn("Outbox poll failed: {}", e.getMostSpecificCause().getMessage());
        }
    }

    /** Publishes due events until none are left (bounded per call). Returns how many were published. */
    public int drain() {
        int count = 0;
        for (int batch = 0; batch < MAX_BATCHES_PER_POLL; batch++) {
            List<ClaimedEvent> claimed = claim();
            for (ClaimedEvent event : claimed) {
                if (publish(event)) {
                    count++;
                }
            }
            if (claimed.size() < properties.batchSize()) {
                break;
            }
        }
        return count;
    }

    List<ClaimedEvent> claim() {
        Instant now = clock.instant();
        List<ClaimedEvent> claimed = jdbc.query("""
                WITH due AS (
                    SELECT id FROM outbox_events
                    WHERE (status = 'PENDING' AND available_at <= ?)
                       OR (status = 'IN_FLIGHT' AND lease_expires_at < ?)
                    ORDER BY available_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED)
                UPDATE outbox_events o
                SET status = 'IN_FLIGHT', leased_by = ?, lease_expires_at = ?, attempts = o.attempts + 1
                FROM due
                WHERE o.id = due.id
                RETURNING o.id, o.event_type, o.aggregate_type, o.aggregate_id, o.payload::text, o.correlation_id,
                          o.attempts, o.created_at, o.trace_context
                """, (rs, n) -> new ClaimedEvent(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getInt(7),
                        rs.getTimestamp(8).toInstant(), rs.getString(9)),
                Timestamp.from(now), Timestamp.from(now), properties.batchSize(), owner,
                Timestamp.from(now.plus(properties.lease())));
        // RETURNING has no order; publish oldest first (best effort — SQS does not keep order anyway).
        claimed.sort(Comparator.comparing(ClaimedEvent::createdAt));
        return claimed;
    }

    private boolean publish(ClaimedEvent event) {
        if (event.correlationId() != null) {
            MDC.put(CorrelationIdFilter.MDC_KEY, event.correlationId());
        }
        // Continues the trace of the request that wrote the event (OBS-04).
        Span span = tracing.start("outbox publish " + event.eventType(), Span.Kind.PRODUCER, event.traceContext())
                .tag("messaging.system", "aws_sqs").tag("outbox.event_id", event.id().toString())
                .tag("outbox.attempt", Integer.toString(event.attempts()));
        try (Tracer.SpanInScope scope = tracing.inScope(span)) {
            publisher.publish(new EventEnvelope(event.id(), event.eventType(), event.aggregateType(),
                    event.aggregateId(), event.createdAt(), event.correlationId(), json.readTree(event.payload())));
        } catch (RuntimeException e) {
            span.error(e);
            recordFailure(event, e);
            return false;
        } finally {
            span.end();
            MDC.remove(CorrelationIdFilter.MDC_KEY);
        }
        Instant now = clock.instant();
        int updated = jdbc.update("""
                UPDATE outbox_events
                SET status = 'PUBLISHED', published_at = ?, lease_expires_at = NULL, leased_by = NULL, last_error = NULL
                WHERE id = ? AND status = 'IN_FLIGHT' AND leased_by = ?
                """, Timestamp.from(now), event.id(), owner);
        if (updated == 0) {
            // Our lease expired during the SQS call and another relay claimed the row: it will publish
            // again (a duplicate the consumers absorb). Do not overwrite its state.
            leasesLost.increment();
            log.warn("Outbox event {} ({}) published, but the lease had passed to another relay",
                    event.id(), event.eventType());
            return true;
        }
        published.increment();
        publishDelay.record(Duration.between(event.createdAt(), now));
        return true;
    }

    private void recordFailure(ClaimedEvent event, RuntimeException error) {
        failures.increment();
        Instant now = clock.instant();
        String message = truncate(error.getClass().getSimpleName() + ": " + error.getMessage());
        boolean last = event.attempts() >= properties.maxAttempts();
        int updated;
        if (last) {
            updated = jdbc.update("""
                    UPDATE outbox_events
                    SET status = 'FAILED', lease_expires_at = NULL, leased_by = NULL, last_error = ?
                    WHERE id = ? AND status = 'IN_FLIGHT' AND leased_by = ?
                    """, message, event.id(), owner);
        } else {
            Duration delay = properties.backoff(event.attempts(), ThreadLocalRandom.current().nextDouble());
            updated = jdbc.update("""
                    UPDATE outbox_events
                    SET status = 'PENDING', available_at = ?, lease_expires_at = NULL, leased_by = NULL, last_error = ?
                    WHERE id = ? AND status = 'IN_FLIGHT' AND leased_by = ?
                    """, Timestamp.from(now.plus(delay)), message, event.id(), owner);
        }
        if (updated == 0) {
            leasesLost.increment();
            return;
        }
        if (last) {
            parked.increment();
            log.error("Outbox event {} ({}) parked as FAILED after {} attempts: {}",
                    event.id(), event.eventType(), event.attempts(), message);
        } else {
            log.warn("Outbox event {} ({}) attempt {} failed, will retry: {}",
                    event.id(), event.eventType(), event.attempts(), message);
        }
    }

    private void refreshBacklog() {
        Instant now = clock.instant();
        if (Duration.between(backlogCheckedAt, now).compareTo(BACKLOG_REFRESH) < 0) {
            return;
        }
        Long rows = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE status IN ('PENDING', 'IN_FLIGHT')", Long.class);
        backlog.set(rows == null ? 0 : rows);
        backlogCheckedAt = now;
    }

    private static String truncate(String message) {
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    record ClaimedEvent(UUID id, String eventType, String aggregateType, UUID aggregateId, String payload,
            String correlationId, int attempts, Instant createdAt, String traceContext) {
    }
}
