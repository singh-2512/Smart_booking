package com.smartbooking.resources;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Resource administration, catalogue search, availability and administrator oversight over HTTP. */
class ResourceApiIntegrationTest extends IntegrationTest {

    private static Map<String, Object> resourceBody(String name, String zone, String type, int capacity,
            List<String> amenities, String opens, String closes) {
        List<Map<String, String>> hours = new ArrayList<>();
        for (String day : List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY")) {
            hours.add(Map.of("day", day, "opens", opens, "closes", closes));
        }
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", "Test resource");
        body.put("type", type);
        body.put("location", "Test City · Floor 1");
        body.put("capacity", capacity);
        body.put("amenities", amenities);
        body.put("timezone", zone);
        body.put("policy", Map.of("holdMinutes", 10, "waitlistOfferMinutes", 30, "slotMinutes", 15,
                "minBookingMinutes", 15, "maxBookingMinutes", 240, "bookingHorizonDays", 365,
                "cancellationCutoffMinutes", 0));
        body.put("operatingHours", hours);
        return body;
    }

    private HttpResponse<String> send(String method, String path, Object body, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode create(String token, Map<String, Object> body) throws Exception {
        HttpResponse<String> response = post("/api/v1/admin/resources", body, token);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return body(response);
    }

    @Test
    void administratorCreatesUpdatesAndDisablesAResourceWithAudit() throws Exception {
        TestUser admin = admin();
        String tag = "Lab-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode created = create(admin.token(), resourceBody(tag, "Europe/London", "MEETING_ROOM", 6,
                List.of("Display", "whiteboard"), "08:00", "18:00"));
        String id = created.get("id").asString();
        assertThat(created.get("amenities").get(0).asString()).isEqualTo("display");
        assertThat(created.get("operatingHours").size()).isEqualTo(7);

        Map<String, Object> change = resourceBody(tag + " renamed", "Europe/London", "MEETING_ROOM", 8,
                List.of("display"), "09:00", "17:00");
        change.put("version", created.get("version").asLong());
        HttpResponse<String> updated = send("PUT", "/api/v1/admin/resources/" + id, change, admin.token());
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(body(updated).get("capacity").asInt()).isEqualTo(8);

        HttpResponse<String> stale = send("PUT", "/api/v1/admin/resources/" + id, change, admin.token());
        assertThat(stale.statusCode()).as("same old version again").isEqualTo(409);
        assertThat(body(stale).get("type").asString()).isEqualTo("/problems/resource-modified");

        TestUser customer = verifiedUser();
        assertThat(get("/api/v1/resources/" + id, customer.token()).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/resources/" + id + "/disable", "", admin.token()).statusCode()).isEqualTo(200);
        assertThat(get("/api/v1/resources/" + id, customer.token()).statusCode()).isEqualTo(404);
        assertThat(body(get("/api/v1/resources?q=" + tag, customer.token())).get("totalItems").asLong()).isZero();
        assertThat(body(get("/api/v1/admin/resources?q=" + tag, admin.token())).get("totalItems").asLong()).isEqualTo(1);

        JsonNode audit = body(get("/api/v1/admin/audit?entityType=resource&entityId=" + id, admin.token()));
        List<String> actions = new ArrayList<>();
        audit.get("items").forEach(a -> actions.add(a.get("action").asString()));
        assertThat(actions).containsExactly("RESOURCE_DISABLED", "RESOURCE_UPDATED", "RESOURCE_CREATED");
        assertThat(audit.get("items").get(0).get("actorEmail").asString()).isEqualTo(admin.email());
    }

    @Test
    void invalidResourceDefinitionsReportEveryField() throws Exception {
        Map<String, Object> bad = resourceBody("Bad", "Mars/Base", "MEETING_ROOM", 0, List.of("ok"), "18:00", "08:00");
        HttpResponse<String> response = post("/api/v1/admin/resources", bad, admin().token());

        assertThat(response.statusCode()).isEqualTo(400);
        List<String> fields = new ArrayList<>();
        body(response).get("errors").forEach(e -> fields.add(e.get("field").asString()));
        assertThat(fields).contains("capacity", "timezone");
    }

    @Test
    void customersCannotAdministerResources() throws Exception {
        TestUser customer = verifiedUser();
        assertThat(post("/api/v1/admin/resources", resourceBody("X", "Etc/UTC", "MEETING_ROOM", 2, List.of(), "08:00",
                "18:00"), customer.token()).statusCode()).isEqualTo(403);
        assertThat(get("/api/v1/admin/bookings", customer.token()).statusCode()).isEqualTo(403);
        assertThat(get("/api/v1/admin/audit", customer.token()).statusCode()).isEqualTo(403);
    }

    @Test
    void searchFiltersByTextTypeCapacityAndAmenitiesWithPaging() throws Exception {
        TestUser admin = admin();
        String tag = "Srch" + UUID.randomUUID().toString().substring(0, 6);
        create(admin.token(), resourceBody(tag + " Alpha", "Etc/UTC", "MEETING_ROOM", 4, List.of("display"), "08:00", "18:00"));
        create(admin.token(), resourceBody(tag + " Beta", "Etc/UTC", "MEETING_ROOM", 12, List.of("display", "catering"), "08:00", "18:00"));
        create(admin.token(), resourceBody(tag + " Court", "Etc/UTC", "SPORTS_FACILITY", 4, List.of("floodlights"), "08:00", "18:00"));
        String token = verifiedUser().token();

        assertThat(body(get("/api/v1/resources?q=" + tag, token)).get("totalItems").asLong()).isEqualTo(3);
        assertThat(body(get("/api/v1/resources?q=" + tag + "&type=SPORTS_FACILITY", token)).get("totalItems").asLong()).isEqualTo(1);
        assertThat(body(get("/api/v1/resources?q=" + tag + "&minCapacity=10", token)).get("items").get(0)
                .get("name").asString()).endsWith("Beta");
        assertThat(body(get("/api/v1/resources?q=" + tag + "&amenity=display&amenity=catering", token))
                .get("totalItems").asLong()).isEqualTo(1);
        JsonNode page = body(get("/api/v1/resources?q=" + tag + "&size=2&sort=capacity,desc", token));
        assertThat(page.get("items").size()).isEqualTo(2);
        assertThat(page.get("totalPages").asInt()).isEqualTo(2);
        assertThat(page.get("items").get(0).get("capacity").asInt()).isEqualTo(12);
        assertThat(get("/api/v1/resources?sort=password", token).statusCode()).isEqualTo(400);
        assertThat(body(get("/api/v1/resources?q=" + "%25", token)).get("totalItems").asLong())
                .as("a literal %% does not match everything").isZero();
        assertThat(get("/api/v1/resources?type=SPACESHIP", token).statusCode()).isEqualTo(400);
    }

    @Test
    void availabilityShowsBookedHeldBlackoutAndAvailableSlots() throws Exception {
        TestUser admin = admin();
        UUID resource = openResource(0);
        LocalDate day = LocalDate.now(ZoneOffset.UTC).plusDays(3);
        Instant ten = day.atTime(10, 0).toInstant(ZoneOffset.UTC);
        TestUser booker = verifiedUser();
        String confirmed = body(postWithKey("/api/v1/bookings/holds", Map.of("resourceId", resource, "startAt",
                ten.toString(), "endAt", ten.plusSeconds(1800).toString()), booker.token(), UUID.randomUUID().toString()))
                .get("id").asString();
        post("/api/v1/bookings/" + confirmed + "/confirm", "", booker.token());
        postWithKey("/api/v1/bookings/holds", Map.of("resourceId", resource, "startAt", ten.plusSeconds(3600).toString(),
                "endAt", ten.plusSeconds(4500).toString()), booker.token(), UUID.randomUUID().toString());
        post("/api/v1/admin/resources/" + resource + "/blackouts", Map.of("startsAt", ten.plusSeconds(7200).toString(),
                "endsAt", ten.plusSeconds(9000).toString(), "reason", "Cleaning"), admin.token());

        HttpResponse<String> response = get("/api/v1/resources/" + resource + "/availability?date=" + day, booker.token());
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        JsonNode slots = body(response).get("days").get(0).get("slots");
        assertThat(slots.size()).isEqualTo(96);
        Map<String, String> byStart = new HashMap<>();
        slots.forEach(s -> byStart.put(s.get("start").asString(), s.get("status").asString()));
        assertThat(byStart.get(ten.toString())).isEqualTo("BOOKED");
        assertThat(byStart.get(ten.plusSeconds(3600).toString())).isEqualTo("HELD");
        assertThat(byStart.get(ten.plusSeconds(7200).toString())).isEqualTo("BLACKOUT");
        assertThat(byStart.get(ten.plusSeconds(10800).toString())).isEqualTo("AVAILABLE");
        assertThat(response.body()).doesNotContain(booker.email()).doesNotContain(booker.id().toString());
    }

    @Test
    void availabilityHasTwentyThreeAndTwentyFiveHourDaysInLondon() throws Exception {
        TestUser admin = admin();
        String id = create(admin.token(), resourceBody("DST " + UUID.randomUUID(), "Europe/London", "MEETING_ROOM", 4,
                List.of(), "00:00", "24:00")).get("id").asString();
        String token = verifiedUser().token();

        assertThat(body(get("/api/v1/resources/" + id + "/availability?date=2027-03-28", token)).get("days").get(0)
                .get("slots").size()).isEqualTo(23 * 4);
        assertThat(body(get("/api/v1/resources/" + id + "/availability?date=2026-10-25", token)).get("days").get(0)
                .get("slots").size()).isEqualTo(25 * 4);
        assertThat(body(get("/api/v1/resources/" + id + "/availability?date=2026-11-02&days=7", token)).get("days")
                .size()).isEqualTo(7);
        assertThat(get("/api/v1/resources/" + id + "/availability?days=8", token).statusCode()).isEqualTo(400);
    }

    @Test
    void blackoutsBlockNewHoldsAndCanBeRemoved() throws Exception {
        TestUser admin = admin();
        UUID resource = openResource(0);
        Instant start = hoursFromNow(72);
        String blackoutId = body(post("/api/v1/admin/resources/" + resource + "/blackouts", Map.of("startsAt",
                start.toString(), "endsAt", start.plusSeconds(3600).toString(), "reason", "Repair"), admin.token()))
                .get("id").asString();
        TestUser user = verifiedUser();
        Map<String, Object> hold = Map.of("resourceId", resource, "startAt", start.toString(), "endAt",
                start.plusSeconds(1800).toString());

        HttpResponse<String> blocked = postWithKey("/api/v1/bookings/holds", hold, user.token(), UUID.randomUUID().toString());
        assertThat(blocked.statusCode()).isEqualTo(422);
        assertThat(body(blocked).get("reasons").get(0).asString()).isEqualTo("BLACKOUT");

        assertThat(send("DELETE", "/api/v1/admin/resources/" + resource + "/blackouts/" + blackoutId, null,
                admin.token()).statusCode()).isEqualTo(204);
        assertThat(postWithKey("/api/v1/bookings/holds", hold, user.token(), UUID.randomUUID().toString()).statusCode())
                .isEqualTo(201);
    }

    @Test
    void disabledResourceRefusesNewHolds() throws Exception {
        TestUser admin = admin();
        UUID resource = openResource(0);
        post("/api/v1/admin/resources/" + resource + "/disable", "", admin.token());
        Instant start = hoursFromNow(74);

        HttpResponse<String> response = postWithKey("/api/v1/bookings/holds", Map.of("resourceId", resource,
                "startAt", start.toString(), "endAt", start.plusSeconds(1800).toString()), verifiedUser().token(),
                UUID.randomUUID().toString());
        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(body(response).get("reasons").get(0).asString()).isEqualTo("RESOURCE_INACTIVE");
    }

    @Test
    void administratorSeesAllBookingsAndCancelsDespiteTheCutoff() throws Exception {
        TestUser admin = admin();
        UUID resource = openResource(7 * 24 * 60);
        TestUser user = verifiedUser();
        Instant start = hoursFromNow(76);
        String id = body(postWithKey("/api/v1/bookings/holds", Map.of("resourceId", resource, "startAt",
                start.toString(), "endAt", start.plusSeconds(1800).toString()), user.token(), UUID.randomUUID().toString()))
                .get("id").asString();
        post("/api/v1/bookings/" + id + "/confirm", "", user.token());

        JsonNode list = body(get("/api/v1/admin/bookings?resourceId=" + resource, admin.token()));
        assertThat(list.get("totalItems").asLong()).isEqualTo(1);
        assertThat(list.get("items").get(0).get("userEmail").asString()).isEqualTo(user.email());

        assertThat(post("/api/v1/bookings/" + id + "/cancel", "", user.token()).statusCode()).isEqualTo(409);
        HttpResponse<String> cancelled = post("/api/v1/admin/bookings/" + id + "/cancel", "", admin.token());
        assertThat(body(cancelled).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(jdbcTemplate.queryForObject("SELECT cancelled_by FROM bookings WHERE id = ?::uuid", UUID.class, id))
                .isEqualTo(admin.id());
    }
}
