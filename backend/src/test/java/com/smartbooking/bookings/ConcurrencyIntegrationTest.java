package com.smartbooking.bookings;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.security.JwtTokenService;
import com.smartbooking.support.IntegrationTest;
import com.smartbooking.users.UserRepository;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Concurrency guarantees through the full HTTP stack and real PostgreSQL (CONC-05, CONC-06,
 * IDEM-06). Every test checks the database invariant directly afterwards — never only the
 * HTTP status codes.
 */
class ConcurrencyIntegrationTest extends IntegrationTest {

    private static final int CONTENDERS = 100;

    @Autowired
    UserRepository users;

    @Autowired
    JwtTokenService tokens;

    /** Verified users created directly in SQL (no BCrypt cost) with freshly issued access tokens. */
    private List<TestUser> verifiedUsers(int count) {
        List<TestUser> created = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            String email = "race-" + id + "@example.test";
            jdbcTemplate.update("""
                    INSERT INTO users (id, email, display_name, password_hash, role, email_verified_at, created_at, updated_at)
                    VALUES (?, ?, 'Racer', '{noop}unused', 'CUSTOMER', now(), now(), now())
                    """, id, email);
            created.add(new TestUser(id, email, tokens.issueAccessToken(users.findById(id).orElseThrow()).value()));
        }
        return created;
    }

    /** Fires all calls at once (after a shared start signal) and returns their status codes. */
    private static List<HttpResponse<String>> race(List<Callable<HttpResponse<String>>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<HttpResponse<String>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<HttpResponse<String>>> futures = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            start.countDown();
            for (Future<HttpResponse<String>> future : futures) {
                results.add(future.get());
            }
        }
        return results;
    }

    private HttpResponse<String> hold(TestUser user, UUID resource, Instant start, Instant end, String key)
            throws Exception {
        return postWithKey("/api/v1/bookings/holds",
                Map.of("resourceId", resource, "startAt", start.toString(), "endAt", end.toString()), user.token(), key);
    }

    private int activeOverlapping(UUID resource, Instant start, Instant end) {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM bookings
                WHERE resource_id = ? AND status IN ('HELD', 'CONFIRMED')
                  AND tstzrange(start_at, end_at, '[)') && tstzrange(?::timestamptz, ?::timestamptz, '[)')
                """, Integer.class, resource, start.toString(), end.toString());
        return n == null ? 0 : n;
    }

    /** No two active bookings of any resource overlap — checked over the whole table. */
    private int overlappingPairsAnywhere() {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM bookings a JOIN bookings b
                  ON a.resource_id = b.resource_id AND a.id < b.id
                 AND a.status IN ('HELD', 'CONFIRMED') AND b.status IN ('HELD', 'CONFIRMED')
                 AND tstzrange(a.start_at, a.end_at, '[)') && tstzrange(b.start_at, b.end_at, '[)')
                """, Integer.class);
        return n == null ? 0 : n;
    }

    private static long count(List<HttpResponse<String>> responses, int status) {
        return responses.stream().filter(r -> r.statusCode() == status).count();
    }

    @RepeatedTest(5)
    void hundredConcurrentHoldsForTheSameSlotProduceExactlyOneActiveBooking(RepetitionInfo repetition) throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(24 * 10 + repetition.getCurrentRepetition());
        Instant end = start.plusSeconds(3600);
        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (TestUser user : verifiedUsers(CONTENDERS)) {
            calls.add(() -> hold(user, resource, start, end, UUID.randomUUID().toString()));
        }

        List<HttpResponse<String>> responses = race(calls);

        assertThat(count(responses, 201)).as("exactly one winner").isEqualTo(1);
        assertThat(count(responses, 409)).as("everyone else gets a conflict").isEqualTo(CONTENDERS - 1);
        assertThat(responses.stream().filter(r -> r.statusCode() == 409)
                .map(r -> body(r).get("type").asString()).distinct().toList())
                .containsExactly("/problems/booking-conflict");
        // The invariant, read straight from the table.
        assertThat(activeOverlapping(resource, start, end)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM bookings WHERE resource_id = ?", Integer.class,
                resource)).as("losers left no rows").isEqualTo(1);
        assertThat(overlappingPairsAnywhere()).isZero();
    }

    @Test
    void concurrentRetriesWithOneIdempotencyKeyCreateOneHoldAndReturnOneResponse() throws Exception {
        TestUser user = verifiedUsers(1).getFirst();
        UUID resource = openResource(0);
        Instant start = hoursFromNow(24 * 11);
        String key = UUID.randomUUID().toString();
        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> hold(user, resource, start, start.plusSeconds(3600), key));
        }

        List<HttpResponse<String>> responses = race(calls);

        assertThat(count(responses, 201)).isEqualTo(10);
        assertThat(responses.stream().map(r -> body(r).get("id").asString()).distinct()).hasSize(1);
        assertThat(responses.stream().filter(r -> "false".equals(r.headers().firstValue("Idempotency-Replayed").orElse("")))
                .count()).as("exactly one request actually executed").isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM bookings WHERE resource_id = ?", Integer.class,
                resource)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM idempotency_records WHERE user_id = ?",
                Integer.class, user.id())).isEqualTo(1);
    }

    @Test
    void contendersForAnExpiredHoldExpireItOnceAndOneOfThemWins() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(24 * 12);
        Instant end = start.plusSeconds(3600);
        List<TestUser> people = verifiedUsers(21);
        String staleId = body(hold(people.getFirst(), resource, start, end, UUID.randomUUID().toString())).get("id").asString();
        jdbcTemplate.update("UPDATE bookings SET hold_expires_at = now() - interval '1 minute' WHERE id = ?::uuid", staleId);
        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (TestUser user : people.subList(1, people.size())) {
            calls.add(() -> hold(user, resource, start, end, UUID.randomUUID().toString()));
        }

        List<HttpResponse<String>> responses = race(calls);

        assertThat(count(responses, 201)).isEqualTo(1);
        assertThat(count(responses, 409)).isEqualTo(19);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM bookings WHERE id = ?::uuid", String.class, staleId))
                .isEqualTo("EXPIRED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_events WHERE entity_id = ?::uuid AND action = 'HOLD_EXPIRED'",
                Integer.class, staleId)).as("expired exactly once").isEqualTo(1);
        assertThat(activeOverlapping(resource, start, end)).isEqualTo(1);
    }

    @Test
    void cancellationRacingWithRebookingNeverYieldsTwoActiveBookings() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(24 * 13);
        Instant end = start.plusSeconds(3600);
        List<TestUser> people = verifiedUsers(21);
        TestUser owner = people.getFirst();
        String id = body(hold(owner, resource, start, end, UUID.randomUUID().toString())).get("id").asString();
        post("/api/v1/bookings/" + id + "/confirm", "", owner.token());

        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        calls.add(() -> post("/api/v1/bookings/" + id + "/cancel", "", owner.token()));
        for (TestUser user : people.subList(1, people.size())) {
            calls.add(() -> hold(user, resource, start, end, UUID.randomUUID().toString()));
        }

        List<HttpResponse<String>> responses = race(calls);

        assertThat(responses.getFirst().statusCode()).as("cancellation succeeds").isEqualTo(200);
        List<HttpResponse<String>> holds = responses.subList(1, responses.size());
        assertThat(count(holds, 201)).as("at most one rebooking wins").isLessThanOrEqualTo(1);
        assertThat(count(holds, 201) + count(holds, 409)).isEqualTo(holds.size());
        assertThat(activeOverlapping(resource, start, end)).isEqualTo((int) count(holds, 201));
        assertThat(overlappingPairsAnywhere()).isZero();
    }

    @Test
    void partiallyOverlappingConcurrentHoldsNeverOverlapInTheDatabase() throws Exception {
        UUID resource = openResource(0);
        // 08:00 UTC: the staggered intervals (up to 1h45m later + 1 h) must not cross midnight, because a
        // booking cannot span two daily opening windows; hoursFromNow() failed this test after 22:00 UTC.
        Instant base = Instant.now().truncatedTo(ChronoUnit.DAYS).plus(Duration.ofDays(14)).plus(Duration.ofHours(8));
        List<TestUser> people = verifiedUsers(40);
        // Staggered 1-hour intervals every 15 minutes: many pairs overlap, some are adjacent.
        Function<Integer, Instant> startOf = i -> base.plusSeconds(900L * (i % 8));
        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < people.size(); i++) {
            TestUser user = people.get(i);
            Instant s = startOf.apply(i);
            calls.add(() -> hold(user, resource, s, s.plusSeconds(3600), UUID.randomUUID().toString()));
        }

        List<HttpResponse<String>> responses = race(calls);

        assertThat(count(responses, 201) + count(responses, 409)).isEqualTo(people.size());
        assertThat(count(responses, 201)).isBetween(1L, 3L); // at most 3 one-hour slots fit in 2h45m of starts
        assertThat(overlappingPairsAnywhere()).isZero();
    }
}
