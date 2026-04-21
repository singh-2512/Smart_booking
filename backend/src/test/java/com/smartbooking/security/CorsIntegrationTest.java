package com.smartbooking.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * No cross-origin access (SEC-04): the SPA and the API share one origin (D-02), so the API has no
 * CORS configuration at all and must never answer with {@code Access-Control-Allow-*}. Without
 * those headers a browser refuses to hand another site the response, including to a preflight.
 */
class CorsIntegrationTest extends IntegrationTest {

    private static final String OTHER_ORIGIN = "https://attacker.example";

    @Test
    void preflightFromAnotherOriginIsNotGranted() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .header("Origin", OTHER_ORIGIN)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "content-type")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()));

        assertThat(response.headers().map().keySet())
                .noneMatch(name -> name.toLowerCase(Locale.ROOT).startsWith("access-control-allow"));
    }

    @Test
    void crossOriginRequestsGetNoAllowOriginHeader() throws Exception {
        for (String path : new String[] {"/api/v1/resources", "/api/v1/users/me", "/api/v1/auth/refresh"}) {
            HttpResponse<String> response = send(HttpRequest.newBuilder(uri(path))
                    .header("Origin", OTHER_ORIGIN)
                    .header("Cookie", "sb_refresh=anything")
                    .method(path.endsWith("refresh") ? "POST" : "GET", HttpRequest.BodyPublishers.noBody()));

            assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).as(path).isEmpty();
            assertThat(response.headers().firstValue("Access-Control-Allow-Credentials")).as(path).isEmpty();
        }
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
