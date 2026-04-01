package com.smartbooking.worker;

import com.smartbooking.bookings.BookingService;
import com.smartbooking.config.WorkerProcess;
import com.smartbooking.waitlist.WaitlistService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Background expiry (BOOK-04, WAIT-08, OBS-11).
 *
 * <p>Holds: due holds are <em>read</em> without locks, then each is expired by
 * {@link BookingService#expireDueHold} in its own transaction — resource lock first, then the row,
 * the same order as every booking write, so the worker can never deadlock with a hold request.
 * Expiring an offer hold expires the offer and promotes the next waiter in that same transaction
 * (D-04). Several worker instances may run this job: the loser of a race finds the hold already
 * expired under the lock and does nothing.
 *
 * <p>Waitlist: waiting entries whose interval has started are expired.
 */
@Component
@WorkerProcess
public class ExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(ExpiryJob.class);

    private final JdbcTemplate jdbc;
    private final BookingService bookings;
    private final WaitlistService waitlist;
    private final WorkerProperties properties;
    private final Clock clock;
    private final Counter holdsExpired;
    private final Counter entriesExpired;
    private final Counter failures;
    private final Timer lag;
    private final Timer runs;

    public ExpiryJob(JdbcTemplate jdbc, BookingService bookings, WaitlistService waitlist, WorkerProperties properties,
            Clock clock, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.bookings = bookings;
        this.waitlist = waitlist;
        this.properties = properties;
        this.clock = clock;
        this.holdsExpired = Counter.builder("holds.expired").tag("source", "worker")
                .description("Holds expired by the background job").register(meters);
        this.entriesExpired = Counter.builder("waitlist.entries.expired")
                .description("Waiting entries expired because their interval started").register(meters);
        this.failures = Counter.builder("expiry.failures").description("Holds the job failed to expire")
                .register(meters);
        this.lag = Timer.builder("holds.expiry.lag")
                .description("Time between a hold's expiry and the job releasing it").register(meters);
        this.runs = Timer.builder("expiry.run").description("Duration of one expiry run").register(meters);
    }

    @Scheduled(fixedDelayString = "${app.worker.expiry-interval}")
    public void poll() {
        try {
            run();
        } catch (DataAccessException e) {
            log.warn("Expiry run failed: {}", e.getMostSpecificCause().getMessage());
        }
    }

    /** One run. Returns the number of holds this run expired. */
    public int run() {
        return runs.record(() -> {
            int expired = expireDueHolds();
            int lapsed = waitlist.expireLapsedEntries(properties.expiryBatchSize());
            entriesExpired.increment(lapsed);
            return expired;
        });
    }

    private int expireDueHolds() {
        Instant now = clock.instant();
        List<DueHold> due = jdbc.query("""
                SELECT id, resource_id, hold_expires_at FROM bookings
                WHERE status = 'HELD' AND hold_expires_at <= ?
                ORDER BY hold_expires_at
                LIMIT ?
                """, (rs, n) -> new DueHold(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getTimestamp(3).toInstant()), Timestamp.from(now), properties.expiryBatchSize());
        int expired = 0;
        for (DueHold hold : due) {
            try {
                if (bookings.expireDueHold(hold.id(), hold.resourceId())) {
                    expired++;
                    holdsExpired.increment();
                    lag.record(Duration.between(hold.expiresAt(), clock.instant()));
                }
            } catch (RuntimeException e) {
                // One failing hold must not stop the batch; it is retried on the next run.
                failures.increment();
                log.warn("Could not expire hold {}: {}", hold.id(), e.getMessage());
            }
        }
        return expired;
    }

    private record DueHold(UUID id, UUID resourceId, Instant expiresAt) {
    }
}
