package com.smartbooking.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.bookings.BookingDtos.CreateHoldRequest;
import com.smartbooking.bookings.BookingService;
import com.smartbooking.support.WorkerIntegrationTest;
import com.smartbooking.waitlist.WaitlistService;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Background expiry of holds, offers and lapsed waitlist entries (BOOK-04, WAIT-08, TEST-13). */
class ExpiryJobIntegrationTest extends WorkerIntegrationTest {

    @Autowired
    ExpiryJob job;

    @Autowired
    BookingService bookingService;

    @Autowired
    WaitlistService waitlistService;

    @Autowired
    WorkerProperties properties;

    @Autowired
    Clock clock;

    @Autowired
    MeterRegistry meters;

    private UUID resource;
    private UUID user;

    @BeforeEach
    void setUp() {
        job.run(); // holds left due by other test classes are not this test's work
        resource = openResource();
        user = insertUser(uniqueEmail(), true);
    }

    @Test
    void expiresDueHoldsWithAuditAndOutboxEvent() {
        Instant start = slot(1);
        UUID hold = insertHold(resource, user, start, start.plus(Duration.ofHours(1)), now().minusSeconds(5));
        double before = meters.counter("holds.expired", "source", "worker").count();

        assertThat(job.run()).isEqualTo(1);

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT status, expired_at FROM bookings WHERE id = ?", hold);
        assertThat(row.get("status")).isEqualTo("EXPIRED");
        assertThat(row.get("expired_at")).isNotNull();
        assertThat(count("SELECT count(*) FROM audit_events WHERE entity_id = ? AND action = 'HOLD_EXPIRED'", hold))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'booking.hold-expired'",
                hold)).isEqualTo(1);
        assertThat(meters.counter("holds.expired", "source", "worker").count()).isEqualTo(before + 1);
        assertThat(meters.timer("holds.expiry.lag").count()).isPositive();
    }

    @Test
    void leavesLiveHoldsAndConfirmedBookingsAlone() {
        Instant start = slot(2);
        UUID live = insertHold(resource, user, start, start.plus(Duration.ofHours(1)), now().plusSeconds(600));
        UUID confirmed = insertHold(resource, user, start.plus(Duration.ofHours(2)), start.plus(Duration.ofHours(3)),
                now().minusSeconds(5));
        jdbcTemplate.update("UPDATE bookings SET status = 'CONFIRMED', confirmed_at = ?, updated_at = ? WHERE id = ?",
                at(-10), at(-10), confirmed);

        assertThat(job.run()).isZero();

        assertThat(status(live)).isEqualTo("HELD");
        assertThat(status(confirmed)).isEqualTo("CONFIRMED");
    }

    @Test
    void anExpiredOfferIsReleasedAndOfferedToTheNextWaiterInTheSameTransaction() {
        Instant start = slot(3);
        Instant end = start.plus(Duration.ofHours(1));
        UUID first = insertUser(uniqueEmail(), true);
        UUID second = insertUser(uniqueEmail(), true);
        UUID offerHold = insertHold(resource, first, start, end, now().minusSeconds(5));
        UUID firstEntry = insertWaitlistEntry(first, start, end, at(-3600));
        jdbcTemplate.update("""
                UPDATE waitlist_entries SET status = 'OFFERED', offered_booking_id = ?, offer_expires_at = ?
                WHERE id = ?""", offerHold, at(-5), firstEntry);
        UUID secondEntry = insertWaitlistEntry(second, start, end, at(-1800));

        assertThat(job.run()).isEqualTo(1);

        assertThat(status(offerHold)).isEqualTo("EXPIRED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM waitlist_entries WHERE id = ?", String.class,
                firstEntry)).isEqualTo("EXPIRED");
        Map<String, Object> promoted = jdbcTemplate.queryForMap(
                "SELECT status, offered_booking_id, offer_expires_at FROM waitlist_entries WHERE id = ?", secondEntry);
        assertThat(promoted.get("status")).isEqualTo("OFFERED");
        UUID newHold = (UUID) promoted.get("offered_booking_id");
        Map<String, Object> hold = jdbcTemplate.queryForMap(
                "SELECT user_id, status, start_at, end_at FROM bookings WHERE id = ?", newHold);
        assertThat(hold.get("user_id")).isEqualTo(second);
        assertThat(hold.get("status")).isEqualTo("HELD");
        assertThat(((Timestamp) hold.get("start_at")).toInstant()).isEqualTo(start);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'waitlist.offer-expired'",
                firstEntry)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'waitlist.offered'",
                secondEntry)).isEqualTo(1);
        // Never two active bookings for the interval, at any point the job left behind.
        assertThat(count("""
                SELECT count(*) FROM bookings WHERE resource_id = ? AND status IN ('HELD', 'CONFIRMED')
                AND tstzrange(start_at, end_at, '[)') && tstzrange(?, ?, '[)')""",
                resource, Timestamp.from(start), Timestamp.from(end))).isEqualTo(1);
    }

    @Test
    void concurrentWorkersExpireEachHoldExactlyOnce() throws Exception {
        UUID other = openResource();
        List<UUID> holds = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Instant start = slot(4).plus(Duration.ofHours(i / 2));
            holds.add(insertHold(i % 2 == 0 ? resource : other, user, start, start.plus(Duration.ofMinutes(30)),
                    now().minusSeconds(5)));
        }
        List<Callable<Integer>> workers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            ExpiryJob instance = new ExpiryJob(jdbcTemplate, bookingService, waitlistService, properties, clock, meters);
            workers.add(instance::run);
        }
        int total = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            for (Future<Integer> result : pool.invokeAll(workers)) {
                total += result.get();
            }
        }

        assertThat(total).isEqualTo(40);
        Object[] ids = holds.toArray(UUID[]::new);
        assertThat(count("SELECT count(*) FROM bookings WHERE id = ANY(?) AND status = 'EXPIRED'", (Object) ids))
                .isEqualTo(40);
        assertThat(count("SELECT count(*) FROM audit_events WHERE entity_id = ANY(?) AND action = 'HOLD_EXPIRED'",
                (Object) ids)).isEqualTo(40);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ANY(?) AND event_type = 'booking.hold-expired'",
                (Object) ids)).isEqualTo(40);
    }

    @Test
    void theJobAndAHoldRequestForTheSameSlotNeverDeadlockOrExpireTwice() throws Exception {
        UUID requester = insertUser(uniqueEmail(), true);
        for (int round = 0; round < 15; round++) {
            Instant start = slot(10).plus(Duration.ofHours(round));
            Instant end = start.plus(Duration.ofHours(1));
            UUID stale = insertHold(resource, user, start, end, now().minusSeconds(5));
            CreateHoldRequest request = new CreateHoldRequest(resource, start.atOffset(ZoneOffset.UTC),
                    end.atOffset(ZoneOffset.UTC));
            List<Callable<Object>> racers = List.of(
                    () -> job.run(),
                    () -> bookingService.createHold(requester, request, UUID.randomUUID().toString()));
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                for (Future<Object> result : pool.invokeAll(racers)) {
                    result.get(); // rethrows a deadlock or any other failure
                }
            }

            assertThat(status(stale)).isEqualTo("EXPIRED");
            assertThat(count("SELECT count(*) FROM audit_events WHERE entity_id = ? AND action = 'HOLD_EXPIRED'", stale))
                    .isEqualTo(1);
            assertThat(count("SELECT count(*) FROM bookings WHERE resource_id = ? AND user_id = ? AND status = 'HELD' "
                    + "AND start_at = ?", resource, requester, Timestamp.from(start))).isEqualTo(1);
        }
    }

    @Test
    void waitingEntriesWhoseIntervalStartedAreExpired() {
        UUID lapsed = insertWaitlistEntry(user, now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.HOURS),
                now().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.HOURS), at(-7200));
        UUID future = insertWaitlistEntry(user, slot(5), slot(5).plus(Duration.ofHours(1)), at(-60));

        job.run();

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM waitlist_entries WHERE id = ?", String.class, lapsed))
                .isEqualTo("EXPIRED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM waitlist_entries WHERE id = ?", String.class, future))
                .isEqualTo("WAITING");
        assertThat(count("SELECT count(*) FROM audit_events WHERE entity_id = ? AND action = 'WAITLIST_ENTRY_EXPIRED'",
                lapsed)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ fixtures

    private Instant now() {
        return clock.instant();
    }

    private Timestamp at(long secondsFromNow) {
        return Timestamp.from(now().plusSeconds(secondsFromNow));
    }

    /** A grid-aligned instant some days ahead, so tests never collide on an interval. */
    private Instant slot(int days) {
        return now().truncatedTo(ChronoUnit.HOURS).plus(Duration.ofDays(days));
    }

    private UUID insertHold(UUID resourceId, UUID userId, Instant start, Instant end, Instant holdExpiresAt) {
        UUID id = UUID.randomUUID();
        Timestamp created = Timestamp.from(holdExpiresAt.minus(Duration.ofMinutes(10)));
        jdbcTemplate.update("""
                INSERT INTO bookings (id, resource_id, user_id, start_at, end_at, status, hold_expires_at,
                                      created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'HELD', ?, ?, ?)""", id, resourceId, userId, Timestamp.from(start),
                Timestamp.from(end), Timestamp.from(holdExpiresAt), created, created);
        return id;
    }

    private UUID insertWaitlistEntry(UUID userId, Instant start, Instant end, Timestamp createdAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO waitlist_entries (id, resource_id, user_id, start_at, end_at, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'WAITING', ?, ?)""", id, resource, userId, Timestamp.from(start),
                Timestamp.from(end), createdAt, createdAt);
        return id;
    }

    private String status(UUID booking) {
        return jdbcTemplate.queryForObject("SELECT status FROM bookings WHERE id = ?", String.class, booking);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
