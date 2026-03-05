package com.smartbooking.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Correlation ids and request-size limits through the real HTTP stack (API-05, SEC-08). */
class ApiConventionsIntegrationTest extends IntegrationTest {

    /** Larger than the 64 KB default limit. */
    private static final String HUGE_JSON = "{\"email\":\"" + "a".repeat(70 * 1024) + "\",\"password\":\"x\"}";

    @Test
    void generatesCorrelationIdWhenNoneIsSent() throws Exception {
        HttpResponse<String> response = get("/api/v1/users/me", null);

        assertThat(response.headers().firstValue("X-Request-Id")).hasValueSatisfying(
                id -> assertThat(id).matches("[0-9a-f-]{36}"));
    }

    @Test
    void reusesWellFormedIncomingCorrelationIdAndAddsItToSecurityProblems() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/users/me"))
                .header("X-Request-Id", "trace-abc.123_XYZ").GET());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("X-Request-Id")).hasValue("trace-abc.123_XYZ");
        assertThat(body(response).get("correlationId").asString()).isEqualTo("trace-abc.123_XYZ");
    }

    @Test
    void replacesMalformedIncomingCorrelationId() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/users/me"))
                .header("X-Request-Id", "<script>alert(1)</script>").GET());

        String id = response.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(id).doesNotContain("<").matches("[0-9a-f-]{36}");
    }

    @Test
    void controllerProblemsCarryTheSameCorrelationIdAsTheHeader() throws Exception {
        HttpResponse<String> response = post("/api/v1/auth/login", Map.of("email", "", "password", ""));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(body(response).get("correlationId").asString())
                .isEqualTo(response.headers().firstValue("X-Request-Id").orElseThrow());
    }

    @Test
    void declaredOversizedBodyIsRejectedBeforeParsing() throws Exception {
        HttpResponse<String> response = post("/api/v1/auth/login", HUGE_JSON);

        assertThat(response.statusCode()).isEqualTo(413);
        JsonNode problem = body(response);
        assertThat(problem.get("type").asString()).isEqualTo("/problems/payload-too-large");
        assertThat(problem.has("correlationId")).isTrue();
    }

    @Test
    void chunkedOversizedBodyIsRejectedWhileReading() throws Exception {
        byte[] bytes = HUGE_JSON.getBytes(StandardCharsets.UTF_8);
        // ofInputStream has no known length, so the client uses chunked transfer encoding.
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))));

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(body(response).get("type").asString()).isEqualTo("/problems/payload-too-large");
    }

    @Test
    void bodyWithinLimitIsProcessedNormally() throws Exception {
        HttpResponse<String> response = post("/api/v1/auth/login",
                Map.of("email", uniqueEmail(), "password", "some long passphrase"));

        assertThat(response.statusCode()).isEqualTo(401);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
