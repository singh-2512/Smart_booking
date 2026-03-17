package com.smartbooking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.security.JwtKeys;
import com.smartbooking.security.JwtProperties;
import com.smartbooking.security.JwtTokenService;
import com.smartbooking.support.IntegrationTest;
import com.smartbooking.users.Role;
import com.smartbooking.users.User;
import com.smartbooking.users.UserRepository;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import tools.jackson.databind.JsonNode;

/** Registration, login and token authentication through the real HTTP stack and PostgreSQL. */
class AuthIntegrationTest extends IntegrationTest {

    private static final String PASSWORD = "correct horse battery staple";

    @Autowired
    UserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtProperties jwtProperties;

    @Autowired
    JwtKeys jwtKeys;

    @Test
    void registerLoginAndReadOwnProfile() throws Exception {
        String email = uniqueEmail();

        HttpResponse<String> registered = register(email, PASSWORD, "Ana Lima");
        assertThat(registered.statusCode()).isEqualTo(202);

        HttpResponse<String> login = login(email, PASSWORD);
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(login.headers().firstValue("Cache-Control")).hasValue("no-store");
        JsonNode token = body(login);
        assertThat(token.get("tokenType").asString()).isEqualTo("Bearer");
        assertThat(token.get("expiresIn").asLong()).isEqualTo(900);
        assertThat(token.get("user").get("role").asString()).isEqualTo("CUSTOMER");
        assertThat(token.get("user").get("emailVerified").asBoolean()).isFalse();

        HttpResponse<String> me = get("/api/v1/users/me", token.get("accessToken").asString());
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(body(me).get("email").asString()).isEqualTo(email);
        assertThat(body(me).get("displayName").asString()).isEqualTo("Ana Lima");
        assertThat(me.body()).doesNotContain("password");
    }

    @Test
    void storesOnlyADelegatingBcryptHash() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD, "Ana");

        String hash = jdbc.queryForObject("select password_hash from users where email = ?", String.class, email);
        assertThat(hash).startsWith("{bcrypt}$2").doesNotContain(PASSWORD);
    }

    @Test
    void emailIsNormalisedForStorageAndLogin() throws Exception {
        String email = uniqueEmail();
        assertThat(register("  " + email.toUpperCase() + " ", PASSWORD, "Ana").statusCode()).isEqualTo(202);

        assertThat(users.findByEmail(email)).isPresent();
        assertThat(login(email.toUpperCase(), PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void duplicateRegistrationIsIndistinguishableAndDoesNotChangeTheAccount() throws Exception {
        String email = uniqueEmail();
        HttpResponse<String> first = register(email, PASSWORD, "Ana");
        HttpResponse<String> second = register(email.toUpperCase(), "another long passphrase here", "Mallory");

        assertThat(second.statusCode()).isEqualTo(first.statusCode()).isEqualTo(202);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(countUsers(email)).isEqualTo(1);
        assertThat(login(email, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(login(email, "another long passphrase here").statusCode()).isEqualTo(401);
    }

    @Test
    void concurrentRegistrationsOfOneEmailCreateExactlyOneAccount() throws Exception {
        String email = uniqueEmail();
        int attempts = 10;
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            calls.add(() -> {
                start.await();
                return register(email, PASSWORD, "Racer").statusCode();
            });
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(attempts)) {
            List<Future<Integer>> results = calls.stream().map(pool::submit).toList();
            start.countDown();
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(202);
            }
        }
        assertThat(countUsers(email)).isEqualTo(1);
    }

    @Test
    void unknownEmailAndWrongPasswordFailIdentically() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD, "Ana");

        HttpResponse<String> wrongPassword = login(email, "not the right passphrase");
        HttpResponse<String> unknownEmail = login(uniqueEmail(), PASSWORD);

        for (HttpResponse<String> response : List.of(wrongPassword, unknownEmail)) {
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("application/problem+json"));
            assertThat(body(response).get("type").asString()).isEqualTo("/problems/invalid-credentials");
        }
        assertThat(body(wrongPassword).get("detail")).isEqualTo(body(unknownEmail).get("detail"));
    }

    @Test
    void weakPasswordIsRejectedWithEveryViolation() throws Exception {
        String email = uniqueEmail();
        HttpResponse<String> response = register(email, "short", "Ana");

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode problem = body(response);
        assertThat(problem.get("type").asString()).isEqualTo("/problems/weak-password");
        assertThat(problem.get("violations").size()).isEqualTo(1);
        assertThat(countUsers(email)).isZero();
    }

    @Test
    void invalidFieldsReturnValidationProblemListingFields() throws Exception {
        HttpResponse<String> response = post("/api/v1/auth/register",
                Map.of("email", "not-an-email", "password", PASSWORD, "displayName", " "));

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode problem = body(response);
        assertThat(problem.get("type").asString()).isEqualTo("/problems/validation-error");
        List<String> fields = new ArrayList<>();
        problem.get("errors").forEach(error -> fields.add(error.get("field").asString()));
        assertThat(fields).containsExactlyInAnyOrder("email", "displayName");
    }

    @Test
    void malformedJsonReturnsProblemWithoutEchoingInput() throws Exception {
        HttpResponse<String> response = post("/api/v1/auth/login", "{\"email\": \"secret-value");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/malformed-request");
        assertThat(response.body()).doesNotContain("secret-value");
    }

    @Test
    void missingTokenGetsBearerChallengeAndProblem() throws Exception {
        HttpResponse<String> response = get("/api/v1/users/me", null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/authentication-required");
    }

    @Test
    void tamperedTokenIsRejected() throws Exception {
        String token = accessTokenFor(uniqueEmail());
        String[] parts = token.split("\\.");
        // Swap the payload for one claiming a different subject; the signature no longer matches.
        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"00000000-0000-0000-0000-000000000000\",\"roles\":[\"ADMIN\"]}").getBytes());
        String forged = parts[0] + "." + forgedPayload + "." + parts[2];

        HttpResponse<String> response = get("/api/v1/users/me", forged);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer error=\"invalid_token\"");
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        String email = uniqueEmail();
        register(email, PASSWORD, "Ana");
        User user = users.findByEmail(email).orElseThrow();
        Clock anHourAgo = Clock.fixed(Instant.now().minus(Duration.ofHours(1)), ZoneOffset.UTC);
        String expired = new JwtTokenService(jwtEncoder, jwtProperties, jwtKeys.signingKey().getKeyID(), anHourAgo)
                .issueAccessToken(user).value();

        assertThat(get("/api/v1/users/me", expired).statusCode()).isEqualTo(401);
    }

    @Test
    void customerCannotReachAdministrativeEndpoints() throws Exception {
        HttpResponse<String> response = get("/api/v1/admin/resources", accessTokenFor(uniqueEmail()));

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/access-denied");
    }

    @Test
    void administratorPassesAuthorizationForAdministrativeEndpoints() throws Exception {
        String email = uniqueEmail();
        users.saveAndFlush(new User(email, "Admin", passwordEncoder.encode(PASSWORD), Role.ADMIN));
        String token = body(login(email, PASSWORD)).get("accessToken").asString();

        assertThat(get("/api/v1/admin/resources", token).statusCode()).isEqualTo(200);
        // Authorised paths without a handler still answer with a Problem Details 404.
        HttpResponse<String> missing = get("/api/v1/admin/no-such-endpoint", token);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(body(missing).get("type").asString()).isEqualTo("/problems/not-found");
    }

    @Test
    void pathsOutsideTheApiAreDenied() throws Exception {
        assertThat(get("/internal/anything", accessTokenFor(uniqueEmail())).statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> register(String email, String password, String displayName) throws Exception {
        return post("/api/v1/auth/register", Map.of("email", email, "password", password, "displayName", displayName));
    }

    private HttpResponse<String> login(String email, String password) throws Exception {
        return post("/api/v1/auth/login", Map.of("email", email, "password", password));
    }

    private String accessTokenFor(String email) throws Exception {
        register(email, PASSWORD, "Ana");
        return body(login(email, PASSWORD)).get("accessToken").asString();
    }

    private int countUsers(String email) {
        Integer count = jdbc.queryForObject("select count(*) from users where email = ?", Integer.class, email);
        return count == null ? 0 : count;
    }
}
