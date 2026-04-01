package com.smartbooking.worker;

import com.smartbooking.config.WorkerProcess;
import com.smartbooking.idempotency.IdempotencyService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Retention clean-up (IDEM-07, outbox retention). Deletes in small batches so no statement holds
 * long locks or bloats one transaction:
 * <ul>
 *   <li>idempotency records past {@code expires_at} (24 h after creation) — an expired record is
 *       already ignored by {@code IdempotencyService}, so deleting it changes no behaviour;</li>
 *   <li>{@code PUBLISHED} outbox rows older than {@code app.worker.outbox-retention} (7 days).
 *       {@code PENDING}, {@code IN_FLIGHT} and {@code FAILED} rows are never deleted.</li>
 * </ul>
 * Audit events and notification deliveries are kept.
 */
@Component
@WorkerProcess
public class MaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceJob.class);

    private final JdbcTemplate jdbc;
    private final IdempotencyService idempotency;
    private final WorkerProperties properties;
    private final Clock clock;
    private final Counter idempotencyDeleted;
    private final Counter outboxDeleted;

    public MaintenanceJob(JdbcTemplate jdbc, IdempotencyService idempotency, WorkerProperties properties, Clock clock,
            MeterRegistry meters) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.properties = properties;
        this.clock = clock;
        this.idempotencyDeleted = Counter.builder("maintenance.deleted").tag("table", "idempotency_records")
                .register(meters);
        this.outboxDeleted = Counter.builder("maintenance.deleted").tag("table", "outbox_events")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${app.worker.maintenance-interval}", initialDelayString = "PT1M")
    public void poll() {
        try {
            run();
        } catch (DataAccessException e) {
            log.warn("Maintenance run failed: {}", e.getMostSpecificCause().getMessage());
        }
    }

    /** One run. Returns the number of rows deleted. */
    public int run() {
        int records = inBatches(() -> idempotency.deleteExpired(properties.cleanupBatchSize()));
        Timestamp before = Timestamp.from(clock.instant().minus(properties.outboxRetention()));
        int events = inBatches(() -> jdbc.update("""
                DELETE FROM outbox_events WHERE id IN (
                    SELECT id FROM outbox_events WHERE status = 'PUBLISHED' AND published_at < ? LIMIT ?)
                """, before, properties.cleanupBatchSize()));
        idempotencyDeleted.increment(records);
        outboxDeleted.increment(events);
        if (records + events > 0) {
            log.info("Retention clean-up deleted {} idempotency records and {} published outbox events",
                    records, events);
        }
        return records + events;
    }

    /** Repeats a batch delete until a batch comes back short. */
    private int inBatches(IntSupplier batch) {
        int total = 0;
        int deleted;
        do {
            deleted = batch.getAsInt();
            total += deleted;
        } while (deleted == properties.cleanupBatchSize());
        return total;
    }
}
