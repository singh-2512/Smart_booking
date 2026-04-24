package com.smartbooking.support;

import com.smartbooking.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for HTTP-level integration tests against real PostgreSQL and Redis.
 * All subclasses share one Spring context (identical configuration), so containers start
 * once per test run. Tests isolate data by using unique emails instead of truncating tables.
 */
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTest {

    protected final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    protected int port;

    @Autowired
    protected JsonMapper json;

    @Autowired
    protected org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.test";
    }

    /** A signed-in test user. */
    public record TestUser(UUID id, String email, String token) {
    }

    protected static final String TEST_PASSWORD = "correct horse battery staple";

    /** Registers, optionally marks the email verified (booking requires it), and signs in. */
    protected TestUser user(boolean verified) throws Exception {
        String email = uniqueEmail();
        post("/api/v1/auth/register", java.util.Map.of("email", email, "password", TEST_PASSWORD, "displayName", "Tester"));
        if (verified) {
            jdbcTemplate.update("UPDATE users SET email_verified_at = now() WHERE email = ?", email);
        }
        JsonNode login = body(post("/api/v1/auth/login", java.util.Map.of("email", email, "password", TEST_PASSWORD)));
        return new TestUser(UUID.fromString(login.get("user").get("id").asString()), email,
                login.get("accessToken").asString());
    }

    protected TestUser verifiedUser() throws Exception {
        return user(true);
    }

    /** Makes an existing user an administrator and returns a fresh token carrying the role. */
    protected TestUser admin() throws Exception {
        TestUser user = verifiedUser();
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", user.id());
        JsonNode login = body(post("/api/v1/auth/login", java.util.Map.of("email", user.email(), "password", TEST_PASSWORD)));
        return new TestUser(user.id(), user.email(), login.get("accessToken").asString());
    }

    /**
     * A fresh resource open 00:00–24:00 every day in UTC, so tests can pick any future time.
     * Policy: hold 10 min, slot 15, length 15–240 min, horizon 365 days, given cancellation cut-off.
     */
    protected UUID openResource(int cancellationCutoffMinutes) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO resources (id, name, resource_type, location, capacity, timezone, min_booking_minutes,
                                       booking_horizon_days, cancellation_cutoff_minutes, created_at, updated_at)
                VALUES (?, ?, 'MEETING_ROOM', 'Test floor', 4, 'Etc/UTC', 15, 365, ?, now(), now())
                """, id, "Test room " + id, cancellationCutoffMinutes);
        jdbcTemplate.update("""
                INSERT INTO resource_operating_hours (resource_id, day_of_week, opens_minute, closes_minute)
                SELECT ?, d, 0, 1440 FROM generate_series(1, 7) AS d
                """, id);
        return id;
    }

    /** Whole hour {@code hoursAhead} hours from now (on any slot grid). */
    protected static java.time.Instant hoursFromNow(int hoursAhead) {
        return java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS)
                .plus(java.time.Duration.ofHours(hoursAhead));
    }

    protected HttpResponse<String> postWithKey(String path, Object body, String token, String idempotencyKey)
            throws Exception {
        HttpRequest.Builder request = request(path, token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> post(String path, Object body, String bearerToken) throws Exception {
        HttpRequest.Builder request = request(path, bearerToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body instanceof String raw ? raw : json.writeValueAsString(body)));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> post(String path, Object body) throws Exception {
        return post(path, body, null);
    }

    protected HttpResponse<String> get(String path, String bearerToken) throws Exception {
        return http.send(request(path, bearerToken).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    protected JsonNode body(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private HttpRequest.Builder request(String path, String bearerToken) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return builder;
    }
}
