package com.smartbooking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import com.smartbooking.users.Role;
import com.smartbooking.users.UserRepository;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Refresh-cookie sessions, CSRF/Origin protection, logout, sessions, password change, email
 * verification, password reset and admin bootstrap (AUTH-02…09, AUTH-11/12/14, SEC-02/03/17).
 */
class AuthSessionIntegrationTest extends IntegrationTest {

    private static final String ORIGIN = "http://localhost:5173"; // app.web.public-origin in the test profile

    @Autowired
    EmailTokenService emailTokens;

    @Autowired
    AdminBootstrap adminBootstrap;

    @Autowired
    UserRepository users;

    /** Login result: the access token and the raw refresh cookie value. */
    private record Session(String accessToken, String refreshCookie, HttpResponse<String> response) {
    }

    private Session login(String email, String password) throws Exception {
        HttpResponse<String> response = post("/api/v1/auth/login", Map.of("email", email, "password", password));
        return new Session(response.statusCode() == 200 ? body(response).get("accessToken").asString() : null,
                cookie(response), response);
    }

    private static String cookie(HttpResponse<String> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("sb_refresh="))
                .map(c -> c.substring("sb_refresh=".length(), c.indexOf(';')))
                .findFirst().orElse(null);
    }

    private HttpResponse<String> cookiePost(String path, String refreshCookie, String origin, boolean customHeader)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (refreshCookie != null) {
            request.header("Cookie", "sb_refresh=" + refreshCookie);
        }
        if (origin != null) {
            request.header("Origin", origin);
        }
        if (customHeader) {
            request.header("X-Requested-With", "smart-booking");
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> refresh(String refreshCookie) throws Exception {
        return cookiePost("/api/v1/auth/refresh", refreshCookie, ORIGIN, true);
    }

    private String registered() throws Exception {
        String email = uniqueEmail();
        post("/api/v1/auth/register", Map.of("email", email, "password", TEST_PASSWORD, "displayName", "Ana"));
        return email;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private UUID userId(String email) {
        return users.findByEmail(email).orElseThrow().getId();
    }

    @Test
    void loginSetsAHardenedRefreshCookieAndASessionClaim() throws Exception {
        Session session = login(registered(), TEST_PASSWORD);

        String setCookie = session.response().headers().allValues("Set-Cookie").getFirst();
        assertThat(setCookie).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/auth", "Max-Age=");
        assertThat(session.refreshCookie()).hasSize(43);
        String payload = new String(java.util.Base64.getUrlDecoder().decode(session.accessToken().split("\\.")[1]));
        assertThat(payload).contains("\"sid\"");
        assertThat(count("SELECT count(*) FROM refresh_tokens WHERE token_hash = ?",
                SecureTokens.hash(session.refreshCookie()))).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", session.refreshCookie()))
                .as("raw token is never stored").isZero();
    }

    @Test
    void refreshRotatesTheTokenAndRejectsTheOldOneWithoutKillingTheSessionInsideTheGrace() throws Exception {
        Session session = login(registered(), TEST_PASSWORD);

        HttpResponse<String> refreshed = refresh(session.refreshCookie());
        assertThat(refreshed.statusCode()).isEqualTo(200);
        String rotated = cookie(refreshed);
        assertThat(rotated).isNotEqualTo(session.refreshCookie());
        assertThat(get("/api/v1/users/me", body(refreshed).get("accessToken").asString()).statusCode()).isEqualTo(200);

        HttpResponse<String> raced = refresh(session.refreshCookie());
        assertThat(raced.statusCode()).isEqualTo(401);
        assertThat(raced.headers().allValues("Set-Cookie").getFirst()).contains("Max-Age=0");
        assertThat(refresh(rotated).statusCode()).as("benign race keeps the session").isEqualTo(200);
    }

    @Test
    void reuseOfARotatedTokenAfterTheGraceRevokesTheWholeSession() throws Exception {
        String email = registered();
        Session session = login(email, TEST_PASSWORD);
        String rotated = cookie(refresh(session.refreshCookie()));
        jdbcTemplate.update("UPDATE refresh_tokens SET rotated_at = now() - interval '1 minute' WHERE token_hash = ?",
                SecureTokens.hash(session.refreshCookie()));

        assertThat(refresh(session.refreshCookie()).statusCode()).isEqualTo(401);
        assertThat(refresh(rotated).statusCode()).as("the stolen family is dead").isEqualTo(401);
        assertThat(count("SELECT count(*) FROM audit_events WHERE actor_id = ? AND action = 'REFRESH_TOKEN_REUSE_DETECTED'",
                userId(email))).isEqualTo(1);
    }

    @Test
    void cookieEndpointsRejectCrossSiteRequests() throws Exception {
        Session session = login(registered(), TEST_PASSWORD);

        assertThat(cookiePost("/api/v1/auth/refresh", session.refreshCookie(), null, true).statusCode()).isEqualTo(403);
        assertThat(cookiePost("/api/v1/auth/refresh", session.refreshCookie(), "https://evil.example", true).statusCode())
                .isEqualTo(403);
        assertThat(cookiePost("/api/v1/auth/refresh", session.refreshCookie(), ORIGIN, false).statusCode()).isEqualTo(403);
        assertThat(cookiePost("/api/v1/auth/logout", session.refreshCookie(), "https://evil.example", true).statusCode())
                .isEqualTo(403);
        assertThat(refresh(session.refreshCookie()).statusCode()).as("session untouched").isEqualTo(200);
    }

    @Test
    void logoutRevokesTheSessionAndClearsTheCookie() throws Exception {
        Session session = login(registered(), TEST_PASSWORD);

        HttpResponse<String> logout = cookiePost("/api/v1/auth/logout", session.refreshCookie(), ORIGIN, true);
        assertThat(logout.statusCode()).isEqualTo(204);
        assertThat(logout.headers().allValues("Set-Cookie").getFirst()).contains("Max-Age=0");
        assertThat(refresh(session.refreshCookie()).statusCode()).isEqualTo(401);
        assertThat(refresh(null).statusCode()).isEqualTo(401);
    }

    @Test
    void sessionsCanBeListedAndRevokedIndividuallyOrAllAtOnce() throws Exception {
        String email = registered();
        Session first = login(email, TEST_PASSWORD);
        Session second = login(email, TEST_PASSWORD);

        JsonNode sessions = body(get("/api/v1/users/me/sessions", second.accessToken()));
        assertThat(sessions.size()).isEqualTo(2);
        String currentId = null;
        String otherId = null;
        for (JsonNode s : sessions) {
            if (s.get("current").asBoolean()) {
                currentId = s.get("id").asString();
            } else {
                otherId = s.get("id").asString();
            }
        }
        assertThat(currentId).isNotNull();

        assertThat(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/users/me/sessions/"
                + otherId)).header("Authorization", "Bearer " + second.accessToken()).DELETE().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
        assertThat(refresh(first.refreshCookie()).statusCode()).isEqualTo(401);
        assertThat(refresh(second.refreshCookie()).statusCode()).isEqualTo(200);

        assertThat(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/users/me/sessions"))
                .header("Authorization", "Bearer " + second.accessToken()).DELETE().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
        assertThat(body(get("/api/v1/users/me/sessions", second.accessToken())).size()).isZero();
    }

    @Test
    void changingThePasswordKeepsThisSessionAndEndsTheOthers() throws Exception {
        String email = registered();
        Session other = login(email, TEST_PASSWORD);
        Session current = login(email, TEST_PASSWORD);
        String newPassword = "a completely different passphrase";

        assertThat(post("/api/v1/users/me/password", Map.of("currentPassword", "wrong wrong wrong", "newPassword",
                newPassword), current.accessToken()).statusCode()).isEqualTo(401);
        assertThat(post("/api/v1/users/me/password", Map.of("currentPassword", TEST_PASSWORD, "newPassword",
                newPassword), current.accessToken()).statusCode()).isEqualTo(204);

        assertThat(refresh(current.refreshCookie()).statusCode()).isEqualTo(200);
        assertThat(refresh(other.refreshCookie()).statusCode()).isEqualTo(401);
        assertThat(login(email, TEST_PASSWORD).response().statusCode()).isEqualTo(401);
        assertThat(login(email, newPassword).response().statusCode()).isEqualTo(200);
    }

    @Test
    void profileNameCanBeChanged() throws Exception {
        Session session = login(registered(), TEST_PASSWORD);
        HttpResponse<String> updated = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                + "/api/v1/users/me")).header("Authorization", "Bearer " + session.accessToken())
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"displayName\":\"  Ana Maria \"}")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(body(updated).get("displayName").asString()).isEqualTo("Ana Maria");
    }

    @Test
    void registrationQueuesTheRightEmailWithoutExposingAnyToken() throws Exception {
        String email = registered();
        UUID id = userId(email);
        post("/api/v1/auth/register", Map.of("email", email, "password", TEST_PASSWORD, "displayName", "Again"));

        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = "
                + "'user.email-verification-requested'", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = "
                + "'user.registration-attempt-existing'", id)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForList("SELECT payload::text FROM outbox_events WHERE aggregate_id = ?",
                String.class, id)).allSatisfy(payload -> assertThat(payload).doesNotContain("token"));
    }

    @Test
    void emailVerificationTokenWorksOnceAndOnlyBeforeExpiry() throws Exception {
        String email = registered();
        UUID id = userId(email);
        String token = emailTokens.issue(EmailTokenService.Purpose.EMAIL_VERIFICATION, id); // as the worker would

        HttpResponse<String> verified = post("/api/v1/auth/verify-email", Map.of("token", token));
        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(body(verified).get("emailVerified").asBoolean()).isTrue();
        assertThat(body(post("/api/v1/auth/verify-email", Map.of("token", token))).get("type").asString())
                .isEqualTo("/problems/invalid-token");

        String expired = emailTokens.issue(EmailTokenService.Purpose.EMAIL_VERIFICATION, id);
        jdbcTemplate.update("UPDATE email_verification_tokens SET created_at = now() - interval '2 hours', "
                + "expires_at = now() - interval '1 hour' WHERE token_hash = ?", SecureTokens.hash(expired));
        assertThat(post("/api/v1/auth/verify-email", Map.of("token", expired)).statusCode()).isEqualTo(400);
    }

    @Test
    void resendVerificationOnlyQueuesForUnverifiedUsers() throws Exception {
        String email = registered();
        UUID id = userId(email);
        Session session = login(email, TEST_PASSWORD);

        assertThat(post("/api/v1/auth/resend-verification", "", session.accessToken()).statusCode()).isEqualTo(202);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = "
                + "'user.email-verification-requested'", id)).isEqualTo(2);

        jdbcTemplate.update("UPDATE users SET email_verified_at = now() WHERE id = ?", id);
        post("/api/v1/auth/resend-verification", "", session.accessToken());
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = "
                + "'user.email-verification-requested'", id)).isEqualTo(2);
    }

    @Test
    void forgotPasswordLooksTheSameForUnknownAndKnownEmails() throws Exception {
        String email = registered();
        HttpResponse<String> known = post("/api/v1/auth/forgot-password", Map.of("email", email));
        HttpResponse<String> unknown = post("/api/v1/auth/forgot-password", Map.of("email", uniqueEmail()));

        assertThat(known.statusCode()).isEqualTo(unknown.statusCode()).isEqualTo(202);
        assertThat(known.body()).isEqualTo(unknown.body());
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = "
                + "'user.password-reset-requested'", userId(email))).isEqualTo(1);
    }

    @Test
    void passwordResetSetsTheNewPasswordEndsAllSessionsAndBurnsTheLink() throws Exception {
        String email = registered();
        UUID id = userId(email);
        Session session = login(email, TEST_PASSWORD);
        String token = emailTokens.issue(EmailTokenService.Purpose.PASSWORD_RESET, id);
        String other = emailTokens.issue(EmailTokenService.Purpose.PASSWORD_RESET, id);
        String newPassword = "my brand new long passphrase";

        HttpResponse<String> weak = post("/api/v1/auth/reset-password", Map.of("token", token, "newPassword", "short"));
        assertThat(body(weak).get("type").asString()).isEqualTo("/problems/weak-password");

        assertThat(post("/api/v1/auth/reset-password", Map.of("token", token, "newPassword", newPassword))
                .statusCode()).as("a rejected weak password did not consume the link").isEqualTo(204);
        assertThat(login(email, newPassword).response().statusCode()).isEqualTo(200);
        assertThat(login(email, TEST_PASSWORD).response().statusCode()).isEqualTo(401);
        assertThat(refresh(session.refreshCookie()).statusCode()).isEqualTo(401);
        assertThat(post("/api/v1/auth/reset-password", Map.of("token", token, "newPassword", newPassword))
                .statusCode()).isEqualTo(400);
        assertThat(post("/api/v1/auth/reset-password", Map.of("token", other, "newPassword", newPassword))
                .statusCode()).as("other outstanding links are invalidated").isEqualTo(400);
    }

    @Test
    void adminBootstrapCreatesOneVerifiedAdministratorAndNeverOverwrites() {
        String email = "bootstrap-" + UUID.randomUUID() + "@example.test";
        AuthProperties.AdminBootstrap config = new AuthProperties.AdminBootstrap(email, "a long admin passphrase", "Ops");

        assertThat(adminBootstrap.bootstrap(config)).isTrue();
        assertThat(adminBootstrap.bootstrap(new AuthProperties.AdminBootstrap(email, "another long passphrase", "X")))
                .isFalse();

        var admin = users.findByEmail(email).orElseThrow();
        assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
        assertThat(admin.isEmailVerified()).isTrue();
        assertThat(admin.getDisplayName()).isEqualTo("Ops");
    }
}
