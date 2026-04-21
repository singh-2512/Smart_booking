package com.smartbooking.bookings;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.io.OutputStream;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Hold → confirm → cancel through HTTP, with idempotency, audit, outbox and ownership checks. */
class BookingApiIntegrationTest extends IntegrationTest {

    private Map<String, Object> holdBody(UUID resource, Instant start, Instant end) {
        return Map.of("resourceId", resource, "startAt", start.toString(), "endAt", end.toString());
    }

    private HttpResponse<String> hold(TestUser user, UUID resource, Instant start, Instant end, String key)
            throws Exception {
        return postWithKey("/api/v1/bookings/holds", holdBody(resource, start, end), user.token(), key);
    }

    private int rows(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    @Test
    void holdConfirmAndReadBack() throws Exception {
        TestUser user = verifiedUser();
        UUID resource = openResource(0);
        Instant start = hoursFromNow(48);

        HttpResponse<String> created = hold(user, resource, start, start.plusSeconds(3600), UUID.randomUUID().toString());
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode booking = body(created);
        String id = booking.get("id").asString();
        assertThat(booking.get("status").asString()).isEqualTo("HELD");
        assertThat(booking.get("holdExpiresAt").isNull()).isFalse();
        assertThat(booking.get("resource").get("timezone").asString()).isEqualTo("Etc/UTC");
        assertThat(created.headers().firstValue("Location")).hasValue("/api/v1/bookings/" + id);
        assertThat(created.headers().firstValue("Idempotency-Replayed")).hasValue("false");

        HttpResponse<String> confirmed = post("/api/v1/bookings/" + id + "/confirm", "", user.token());
        assertThat(confirmed.statusCode()).isEqualTo(200);
        assertThat(body(confirmed).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(body(post("/api/v1/bookings/" + id + "/confirm", "", user.token())).get("status").asString())
                .isEqualTo("CONFIRMED");

        assertThat(body(get("/api/v1/bookings/" + id, user.token())).get("status").asString()).isEqualTo("CONFIRMED");
        JsonNode mine = body(get("/api/v1/bookings/mine", user.token()));
        assertThat(mine.get("totalItems").asLong()).isEqualTo(1);
        assertThat(mine.get("items").get(0).get("id").asString()).isEqualTo(id);
        assertThat(body(get("/api/v1/bookings/mine?when=past", user.token())).get("totalItems").asLong()).isZero();

        UUID bookingId = UUID.fromString(id);
        assertThat(rows("SELECT count(*) FROM audit_events WHERE entity_id = ? AND action IN ('HOLD_CREATED','BOOKING_CONFIRMED')",
                bookingId)).isEqualTo(2);
        assertThat(rows("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND status = 'PENDING'", bookingId))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT correlation_id FROM audit_events WHERE entity_id = ? "
                + "AND action = 'HOLD_CREATED'", String.class, bookingId))
                .isEqualTo(created.headers().firstValue("X-Request-Id").orElseThrow());
    }

    @Test
    void unverifiedUserCannotHold() throws Exception {
        TestUser user = user(false);
        Instant start = hoursFromNow(48);

        HttpResponse<String> response = hold(user, openResource(0), start, start.plusSeconds(3600), "k-" + UUID.randomUUID());

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/email-not-verified");
    }

    @Test
    void holdRequiresAnIdempotencyKey() throws Exception {
        Instant start = hoursFromNow(48);
        HttpResponse<String> response = hold(verifiedUser(), openResource(0), start, start.plusSeconds(3600), null);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/idempotency-key-invalid");
    }

    @Test
    void retryWithTheSameKeyReplaysTheOriginalResponseAndCreatesOneHold() throws Exception {
        TestUser user = verifiedUser();
        UUID resource = openResource(0);
        Instant start = hoursFromNow(50);
        String key = UUID.randomUUID().toString();

        HttpResponse<String> first = hold(user, resource, start, start.plusSeconds(3600), key);
        HttpResponse<String> retry = hold(user, resource, start, start.plusSeconds(3600), key);

        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.headers().firstValue("Idempotency-Replayed")).hasValue("true");
        assertThat(body(retry)).isEqualTo(body(first));
        assertThat(rows("SELECT count(*) FROM bookings WHERE resource_id = ?", resource)).isEqualTo(1);
    }

    /**
     * IDEM-08: the client gives up before the response arrives (timeout, dropped connection) and
     * retries. The first request is written on a raw socket that is closed without reading, so the
     * server completes it with nobody listening; the retry must return that hold, not create another.
     */
    @Test
    void retryAfterTheClientAbandonedTheFirstRequestReturnsTheSameHold() throws Exception {
        TestUser user = verifiedUser();
        UUID resource = openResource(0);
        Instant start = hoursFromNow(56);
        String key = UUID.randomUUID().toString();
        byte[] payload = json.writeValueAsBytes(holdBody(resource, start, start.plusSeconds(3600)));

        try (Socket socket = new Socket("localhost", port)) {
            OutputStream out = socket.getOutputStream();
            out.write(("POST /api/v1/bookings/holds HTTP/1.1\r\nHost: localhost\r\n"
                    + "Authorization: Bearer " + user.token() + "\r\nIdempotency-Key: " + key + "\r\n"
                    + "Content-Type: application/json\r\nContent-Length: " + payload.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.write(payload);
            out.flush();
        } // closed without reading the response
        Instant deadline = Instant.now().plusSeconds(10);
        while (rows("SELECT count(*) FROM bookings WHERE resource_id = ?", resource) == 0) {
            assertThat(Instant.now()).as("abandoned request was processed").isBefore(deadline);
            Thread.sleep(50);
        }
        UUID firstId = jdbcTemplate.queryForObject("SELECT id FROM bookings WHERE resource_id = ?", UUID.class, resource);

        HttpResponse<String> retry = hold(user, resource, start, start.plusSeconds(3600), key);

        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.headers().firstValue("Idempotency-Replayed")).hasValue("true");
        assertThat(body(retry).get("id").asString()).isEqualTo(firstId.toString());
        assertThat(rows("SELECT count(*) FROM bookings WHERE resource_id = ?", resource)).isEqualTo(1);
    }

    @Test
    void sameKeyWithADifferentBodyIsRejected() throws Exception {
        TestUser user = verifiedUser();
        UUID resource = openResource(0);
        Instant start = hoursFromNow(52);
        String key = UUID.randomUUID().toString();
        hold(user, resource, start, start.plusSeconds(3600), key);

        HttpResponse<String> reused = hold(user, resource, start.plusSeconds(3600), start.plusSeconds(7200), key);

        assertThat(reused.statusCode()).isEqualTo(409);
        assertThat(body(reused).get("type").asString()).isEqualTo("/problems/idempotency-key-reused");
    }

    @Test
    void keysAreScopedPerUser() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(54);
        String sharedKey = "shared-key-" + UUID.randomUUID();

        assertThat(hold(verifiedUser(), resource, start, start.plusSeconds(3600), sharedKey).statusCode()).isEqualTo(201);
        assertThat(hold(verifiedUser(), resource, start.plusSeconds(3600), start.plusSeconds(7200), sharedKey).statusCode())
                .isEqualTo(201);
    }

    @Test
    void overlappingHoldGetsConflictAndLeavesNoTrace() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(56);
        hold(verifiedUser(), resource, start, start.plusSeconds(3600), UUID.randomUUID().toString());
        TestUser other = verifiedUser();
        String key = UUID.randomUUID().toString();

        HttpResponse<String> conflict = hold(other, resource, start.plusSeconds(1800), start.plusSeconds(5400), key);

        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(body(conflict).get("type").asString()).isEqualTo("/problems/booking-conflict");
        // The failed transaction rolled back completely: no booking, audit, outbox or idempotency row.
        assertThat(rows("SELECT count(*) FROM bookings WHERE user_id = ?", other.id())).isZero();
        assertThat(rows("SELECT count(*) FROM audit_events WHERE actor_id = ? AND entity_type = 'booking'", other.id()))
                .isZero();
        assertThat(rows("SELECT count(*) FROM idempotency_records WHERE user_id = ?", other.id())).isZero();
    }

    @Test
    void adjacentHoldsAreBothAccepted() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(58);

        assertThat(hold(verifiedUser(), resource, start, start.plusSeconds(3600), UUID.randomUUID().toString())
                .statusCode()).isEqualTo(201);
        assertThat(hold(verifiedUser(), resource, start.plusSeconds(3600), start.plusSeconds(7200),
                UUID.randomUUID().toString()).statusCode()).isEqualTo(201);
    }

    @Test
    void staleHoldIsExpiredInsideTheNewHoldTransaction() throws Exception {
        UUID resource = openResource(0);
        Instant start = hoursFromNow(60);
        String staleId = body(hold(verifiedUser(), resource, start, start.plusSeconds(3600),
                UUID.randomUUID().toString())).get("id").asString();
        // Simulate a hold whose expiry passed before the worker ran.
        jdbcTemplate.update("UPDATE bookings SET hold_expires_at = now() - interval '1 minute' WHERE id = ?::uuid", staleId);

        HttpResponse<String> fresh = hold(verifiedUser(), resource, start, start.plusSeconds(3600),
                UUID.randomUUID().toString());

        assertThat(fresh.statusCode()).isEqualTo(201);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM bookings WHERE id = ?::uuid", String.class, staleId))
                .isEqualTo("EXPIRED");
        assertThat(rows("SELECT count(*) FROM audit_events WHERE entity_id = ?::uuid AND action = 'HOLD_EXPIRED'",
                staleId)).isEqualTo(1);
    }

    @Test
    void confirmingAnExpiredHoldFails() throws Exception {
        TestUser user = verifiedUser();
        Instant start = hoursFromNow(62);
        String id = body(hold(user, openResource(0), start, start.plusSeconds(3600), UUID.randomUUID().toString()))
                .get("id").asString();
        jdbcTemplate.update("UPDATE bookings SET hold_expires_at = now() - interval '1 second' WHERE id = ?::uuid", id);

        HttpResponse<String> response = post("/api/v1/bookings/" + id + "/confirm", "", user.token());

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/hold-expired");
    }

    @Test
    void cancellationFreesTheSlotAndRespectsTheCutoff() throws Exception {
        TestUser user = verifiedUser();
        UUID strict = openResource(7 * 24 * 60); // a week's notice required
        Instant soon = hoursFromNow(48);
        String confirmedId = body(hold(user, strict, soon, soon.plusSeconds(3600), UUID.randomUUID().toString()))
                .get("id").asString();
        post("/api/v1/bookings/" + confirmedId + "/confirm", "", user.token());

        HttpResponse<String> tooLate = post("/api/v1/bookings/" + confirmedId + "/cancel", "", user.token());
        assertThat(tooLate.statusCode()).isEqualTo(409);
        assertThat(body(tooLate).get("type").asString()).isEqualTo("/problems/cancellation-window-closed");

        UUID relaxed = openResource(0);
        String id = body(hold(user, relaxed, soon, soon.plusSeconds(3600), UUID.randomUUID().toString()))
                .get("id").asString();
        post("/api/v1/bookings/" + id + "/confirm", "", user.token());
        HttpResponse<String> cancelled = post("/api/v1/bookings/" + id + "/cancel", "", user.token());
        assertThat(body(cancelled).get("status").asString()).isEqualTo("CANCELLED");

        assertThat(hold(verifiedUser(), relaxed, soon, soon.plusSeconds(3600), UUID.randomUUID().toString())
                .statusCode()).as("cancelled booking no longer blocks the slot").isEqualTo(201);
    }

    @Test
    void anotherUsersBookingIsInvisibleAndUntouchable() throws Exception {
        TestUser owner = verifiedUser();
        TestUser intruder = verifiedUser();
        Instant start = hoursFromNow(64);
        String id = body(hold(owner, openResource(0), start, start.plusSeconds(3600), UUID.randomUUID().toString()))
                .get("id").asString();

        assertThat(get("/api/v1/bookings/" + id, intruder.token()).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/bookings/" + id + "/confirm", "", intruder.token()).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/bookings/" + id + "/cancel", "", intruder.token()).statusCode()).isEqualTo(404);
        assertThat(body(get("/api/v1/bookings/mine", intruder.token())).get("totalItems").asLong()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM bookings WHERE id = ?::uuid", String.class, id))
                .isEqualTo("HELD");

        assertThat(get("/api/v1/bookings/" + id, admin().token()).statusCode()).isEqualTo(200);
    }

    @Test
    void windowRulesAreEnforcedWithReasons() throws Exception {
        Instant offGrid = hoursFromNow(66).plusSeconds(600); // :10 past the hour, 15-minute grid
        HttpResponse<String> response = hold(verifiedUser(), openResource(0), offGrid, offGrid.plusSeconds(3600),
                UUID.randomUUID().toString());

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(body(response).get("reasons").get(0).asString()).isEqualTo("OFF_GRID");
    }

    @Test
    void unknownResourceIsNotFound() throws Exception {
        Instant start = hoursFromNow(68);
        assertThat(hold(verifiedUser(), UUID.randomUUID(), start, start.plusSeconds(3600), UUID.randomUUID().toString())
                .statusCode()).isEqualTo(404);
    }
}
