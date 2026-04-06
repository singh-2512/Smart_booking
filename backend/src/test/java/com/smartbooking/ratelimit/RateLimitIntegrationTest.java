package com.smartbooking.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestPropertySource;

/** Distributed rate limiting on real Redis (REDIS-04…06, REDIS-08, REDIS-10). Small limits, own context. */
@TestPropertySource(properties = {
        "app.rate-limits.enabled=true",
        "app.rate-limits.rules.login-ip.capacity=3",
        "app.rate-limits.rules.login-account.capacity=2",
        "app.rate-limits.rules.hold-user.capacity=2",
        // The test client connects from loopback; treat it as our proxy so X-Forwarded-For names the client.
        "app.web.trusted-proxies=127.0.0.1/32,::1/128"})
class RateLimitIntegrationTest extends IntegrationTest {

    @Autowired
    RateLimiter limiter;

    @Autowired
    RateLimitProperties properties;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void loginIsLimitedPerClientAddressWithRetryAfter() throws Exception {
        String client = randomAddress();
        for (int i = 0; i < 3; i++) {
            assertThat(login(uniqueEmail(), client).statusCode()).isEqualTo(401);
        }

        HttpResponse<String> limited = login(uniqueEmail(), client);

        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow())).isBetween(1L, 60L);
        assertThat(body(limited).get("type").asString()).endsWith("/problems/rate-limited");
        assertThat(body(limited).get("correlationId")).isNotNull();
        // Another client is unaffected.
        assertThat(login(uniqueEmail(), randomAddress()).statusCode()).isEqualTo(401);
    }

    @Test
    void loginIsAlsoLimitedPerAccountAcrossAddresses() throws Exception {
        String email = uniqueEmail(); // the account need not exist: the response must not tell
        assertThat(login(email, randomAddress()).statusCode()).isEqualTo(401);
        assertThat(login(email, randomAddress()).statusCode()).isEqualTo(401);

        assertThat(login(email, randomAddress()).statusCode()).isEqualTo(429);
        assertThat(login(email.toUpperCase(), randomAddress()).statusCode()).isEqualTo(429); // normalised
    }

    @Test
    void holdsAreLimitedPerUserWhateverAddressTheyComeFrom() throws Exception {
        TestUser user = verifiedUser();
        UUID resource = openResource(0);
        for (int i = 0; i < 2; i++) {
            assertThat(hold(user, resource, i, randomAddress()).statusCode()).isEqualTo(201);
        }

        assertThat(hold(user, resource, 2, randomAddress()).statusCode()).isEqualTo(429);
        assertThat(hold(verifiedUser(), resource, 3, randomAddress()).statusCode()).isEqualTo(201);
    }

    @Test
    void theLuaBucketNeverOverspendsUnderConcurrency() throws Exception {
        String identity = "ip:" + randomAddress();
        List<Callable<Boolean>> requests = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            requests.add(() -> limiter.check("login-ip", identity).allowed());
        }
        int allowed = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            for (Future<Boolean> result : pool.invokeAll(requests)) {
                allowed += result.get() ? 1 : 0;
            }
        }

        assertThat(allowed).isEqualTo(3);
        // Keys hold a hash, never the address itself.
        assertThat(redis.keys("sb:rl:login-ip:*")).noneMatch(key -> key.contains(identity));
    }

    @Test
    void withRedisDownCredentialEndpointsKeepALocalLimitAndBookingEndpointsStayOpen() {
        LettuceConnectionFactory dead = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", 1),
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(300)).build());
        dead.afterPropertiesSet();
        dead.start();
        try {
            SimpleMeterRegistry meters = new SimpleMeterRegistry();
            RateLimiter degraded = new RateLimiter(new StringRedisTemplate(dead), properties, meters);

            // login-ip capacity 3 → local fallback at half capacity (1) per instance.
            assertThat(degraded.check("login-ip", "ip:198.51.100.1").allowed()).isTrue();
            RateLimiter.Decision second = degraded.check("login-ip", "ip:198.51.100.1");
            assertThat(second.allowed()).isFalse();
            assertThat(second.retryAfter()).isPositive();
            // hold-user fails open: the database still prevents double bookings.
            for (int i = 0; i < 5; i++) {
                assertThat(degraded.check("hold-user", "user:" + UUID.randomUUID()).allowed()).isTrue();
            }
            assertThat(meters.counter("ratelimit.redis.failures", "rule", "login-ip", "policy", "LOCAL_FALLBACK")
                    .count()).isEqualTo(2);
            assertThat(meters.counter("ratelimit.redis.failures", "rule", "hold-user", "policy", "ALLOW").count())
                    .isEqualTo(5);
        } finally {
            dead.destroy();
        }
    }

    private HttpResponse<String> login(String email, String clientAddress) throws Exception {
        return send("/api/v1/auth/login", Map.of("email", email, "password", "not the password"), null, clientAddress,
                null);
    }

    private HttpResponse<String> hold(TestUser user, UUID resource, int slot, String clientAddress) throws Exception {
        java.time.Instant start = hoursFromNow(48 + slot);
        return send("/api/v1/bookings/holds", Map.of("resourceId", resource.toString(), "startAt", start.toString(),
                "endAt", start.plus(Duration.ofHours(1)).toString()), user.token(), clientAddress, UUID.randomUUID().toString());
    }

    private HttpResponse<String> send(String path, Object body, String token, String clientAddress,
            String idempotencyKey) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", clientAddress)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String randomAddress() {
        java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
        return "203.0." + r.nextInt(0, 256) + "." + r.nextInt(1, 255);
    }
}
