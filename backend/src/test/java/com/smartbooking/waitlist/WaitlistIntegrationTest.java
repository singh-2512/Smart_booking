package com.smartbooking.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Waitlist join, FIFO atomic promotion, accept/decline/expiry and races (WAIT-01…12, D-04). */
class WaitlistIntegrationTest extends IntegrationTest {

    private HttpResponse<String> hold(TestUser user, UUID resource, Instant start, Instant end) throws Exception {
        return postWithKey("/api/v1/bookings/holds", Map.of("resourceId", resource, "startAt", start.toString(),
                "endAt", end.toString()), user.token(), UUID.randomUUID().toString());
    }

    private String confirmedBooking(TestUser user, UUID resource, Instant start, Instant end) throws Exception {
        String id = body(hold(user, resource, start, end)).get("id").asString();
        post("/api/v1/bookings/" + id + "/confirm", "", user.token());
        return id;
    }

    private HttpResponse<String> join(TestUser user, UUID resource, Instant start, Instant end) throws Exception {
        return post("/api/v1/waitlist", Map.of("resourceId", resource, "startAt", start.toString(), "endAt",
                end.toString()), user.token());
    }

    private JsonNode entry(TestUser user, String id) throws Exception {
        return body(get("/api/v1/waitlist/" + id, user.token()));
    }

    private int activeOverlapping(UUID resource, Instant start, Instant end) {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM bookings WHERE resource_id = ? AND status IN ('HELD','CONFIRMED')
                  AND tstzrange(start_at, end_at, '[)') && tstzrange(?::timestamptz, ?::timestamptz, '[)')
                """, Integer.class, resource, start.toString(), end.toString());
        return n == null ? 0 : n;
    }

    @Test
    void joiningRequiresATakenSlotAndIsUniquePerUser() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(90);
        TestUser waiter = verifiedUser();

        HttpResponse<String> free = join(waiter, resource, start, start.plusSeconds(3600));
        assertThat(free.statusCode()).isEqualTo(409);
        assertThat(body(free).get("type").asString()).isEqualTo("/problems/slot-available");

        confirmedBooking(verifiedUser(), resource, start, start.plusSeconds(3600));
        HttpResponse<String> joined = join(waiter, resource, start, start.plusSeconds(3600));
        assertThat(joined.statusCode()).isEqualTo(201);
        assertThat(body(joined).get("status").asString()).isEqualTo("WAITING");
        assertThat(body(join(waiter, resource, start, start.plusSeconds(3600))).get("type").asString())
                .isEqualTo("/problems/waitlist-duplicate");
        assertThat(join(user(false), resource, start, start.plusSeconds(3600)).statusCode()).isEqualTo(403);
    }

    @Test
    void cancellationOffersTheSlotToTheFirstWaiterAtomically() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(92);
        Instant end = start.plusSeconds(3600);
        TestUser owner = verifiedUser();
        String booking = confirmedBooking(owner, resource, start, end);
        TestUser first = verifiedUser();
        TestUser second = verifiedUser();
        String firstEntry = body(join(first, resource, start, end)).get("id").asString();
        String secondEntry = body(join(second, resource, start, end)).get("id").asString();

        post("/api/v1/bookings/" + booking + "/cancel", "", owner.token());

        JsonNode offered = entry(first, firstEntry);
        assertThat(offered.get("status").asString()).isEqualTo("OFFERED");
        assertThat(entry(second, secondEntry).get("status").asString()).isEqualTo("WAITING");
        String offerBooking = offered.get("offeredBookingId").asString();
        assertThat(jdbcTemplate.queryForObject("SELECT user_id FROM bookings WHERE id = ?::uuid", UUID.class,
                offerBooking)).isEqualTo(first.id());
        // The freed slot was never available to anyone else.
        assertThat(hold(verifiedUser(), resource, start, end).statusCode()).isEqualTo(409);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?::uuid "
                + "AND event_type = 'waitlist.offered'", Integer.class, firstEntry)).isEqualTo(1);

        HttpResponse<String> accepted = post("/api/v1/waitlist/" + firstEntry + "/accept", "", first.token());
        assertThat(accepted.statusCode()).isEqualTo(200);
        assertThat(body(accepted).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(entry(first, firstEntry).get("status").asString()).isEqualTo("ACCEPTED");
    }

    @Test
    void declinedAndExpiredOffersMoveToTheNextWaiter() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(94);
        Instant end = start.plusSeconds(3600);
        TestUser owner = verifiedUser();
        String booking = confirmedBooking(owner, resource, start, end);
        TestUser a = verifiedUser();
        TestUser b = verifiedUser();
        TestUser c = verifiedUser();
        String ea = body(join(a, resource, start, end)).get("id").asString();
        String eb = body(join(b, resource, start, end)).get("id").asString();
        String ec = body(join(c, resource, start, end)).get("id").asString();
        post("/api/v1/bookings/" + booking + "/cancel", "", owner.token());

        assertThat(body(post("/api/v1/waitlist/" + ea + "/decline", "", a.token())).get("status").asString())
                .isEqualTo("DECLINED");
        JsonNode offerB = entry(b, eb);
        assertThat(offerB.get("status").asString()).isEqualTo("OFFERED");

        // B lets the offer lapse; the next booking attempt expires it and C is offered in that transaction.
        jdbcTemplate.update("UPDATE bookings SET hold_expires_at = now() - interval '1 minute' WHERE id = ?::uuid",
                offerB.get("offeredBookingId").asString());
        assertThat(hold(verifiedUser(), resource, start, end).statusCode()).isEqualTo(409);
        assertThat(entry(b, eb).get("status").asString()).isEqualTo("EXPIRED");
        assertThat(entry(c, ec).get("status").asString()).isEqualTo("OFFERED");
        assertThat(post("/api/v1/waitlist/" + eb + "/accept", "", b.token()).statusCode()).isEqualTo(409);
        assertThat(activeOverlapping(resource, start, end)).isEqualTo(1);
    }

    @Test
    void waiterIsOfferedOnlyWhenTheirWholeExactIntervalIsFree() throws Exception {
        UUID resource = openResource(0);
        Instant ten = hoursFromNow(96);
        TestUser x = verifiedUser();
        TestUser y = verifiedUser();
        String first = confirmedBooking(x, resource, ten, ten.plusSeconds(3600));
        confirmedBooking(y, resource, ten.plusSeconds(3600), ten.plusSeconds(7200));
        TestUser waiter = verifiedUser();
        String entryId = body(join(waiter, resource, ten, ten.plusSeconds(7200))).get("id").asString();

        post("/api/v1/bookings/" + first + "/cancel", "", x.token());

        assertThat(entry(waiter, entryId).get("status").asString()).as("second hour still booked").isEqualTo("WAITING");
        assertThat(hold(verifiedUser(), resource, ten, ten.plusSeconds(3600)).statusCode())
                .as("the freed hour is bookable; no different range is offered").isEqualTo(201);
    }

    @Test
    void leavingTheWaitlistWithAnOpenOfferPassesItOn() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(98);
        Instant end = start.plusSeconds(3600);
        TestUser owner = verifiedUser();
        String booking = confirmedBooking(owner, resource, start, end);
        TestUser a = verifiedUser();
        TestUser b = verifiedUser();
        String ea = body(join(a, resource, start, end)).get("id").asString();
        String eb = body(join(b, resource, start, end)).get("id").asString();
        post("/api/v1/bookings/" + booking + "/cancel", "", owner.token());

        HttpResponse<String> left = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                + "/api/v1/waitlist/" + ea)).header("Authorization", "Bearer " + a.token()).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(body(left).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(entry(b, eb).get("status").asString()).isEqualTo("OFFERED");
        assertThat(activeOverlapping(resource, start, end)).isEqualTo(1);
    }

    @Test
    void anotherUsersEntryIsInvisible() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(100);
        confirmedBooking(verifiedUser(), resource, start, start.plusSeconds(3600));
        TestUser waiter = verifiedUser();
        String id = body(join(waiter, resource, start, start.plusSeconds(3600))).get("id").asString();
        TestUser intruder = verifiedUser();

        assertThat(get("/api/v1/waitlist/" + id, intruder.token()).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/waitlist/" + id + "/accept", "", intruder.token()).statusCode()).isEqualTo(404);
        assertThat(body(get("/api/v1/waitlist/mine", intruder.token())).get("totalItems").asLong()).isZero();
        assertThat(body(get("/api/v1/waitlist/mine", waiter.token())).get("totalItems").asLong()).isEqualTo(1);
    }

    @Test
    void newBookingsRacingWithPromotionNeverBeatTheWaiter() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(102);
        Instant end = start.plusSeconds(3600);
        TestUser owner = verifiedUser();
        String booking = confirmedBooking(owner, resource, start, end);
        TestUser waiter = verifiedUser();
        String entryId = body(join(waiter, resource, start, end)).get("id").asString();
        List<TestUser> racers = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            racers.add(verifiedUser());
        }

        List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
        calls.add(() -> post("/api/v1/bookings/" + booking + "/cancel", "", owner.token()));
        for (TestUser racer : racers) {
            calls.add(() -> hold(racer, resource, start, end));
        }
        CountDownLatch go = new CountDownLatch(1);
        List<HttpResponse<String>> responses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<HttpResponse<String>>> futures = calls.stream().map(c -> pool.submit(() -> {
                go.await();
                return c.call();
            })).toList();
            go.countDown();
            for (Future<HttpResponse<String>> f : futures) {
                responses.add(f.get());
            }
        }

        assertThat(responses.getFirst().statusCode()).isEqualTo(200);
        assertThat(responses.subList(1, responses.size())).allSatisfy(r -> assertThat(r.statusCode()).isEqualTo(409));
        assertThat(entry(waiter, entryId).get("status").asString()).isEqualTo("OFFERED");
        assertThat(activeOverlapping(resource, start, end)).isEqualTo(1);
    }
}
