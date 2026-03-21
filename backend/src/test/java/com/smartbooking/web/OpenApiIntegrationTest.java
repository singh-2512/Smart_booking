package com.smartbooking.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The published OpenAPI document covers the API and its security model (API-04). */
class OpenApiIntegrationTest extends IntegrationTest {

    @Test
    void documentListsEveryEndpointWithBearerSecurityAndPublicAuthEndpoints() throws Exception {
        HttpResponse<String> response = get("/api/v1/docs/openapi.json", null);
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode doc = body(response);

        List<String> paths = new ArrayList<>();
        doc.get("paths").propertyNames().forEach(paths::add);
        assertThat(paths).contains(
                "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                "/api/v1/auth/verify-email", "/api/v1/auth/resend-verification", "/api/v1/auth/forgot-password",
                "/api/v1/auth/reset-password", "/api/v1/users/me", "/api/v1/users/me/password",
                "/api/v1/users/me/sessions", "/api/v1/resources", "/api/v1/resources/{id}",
                "/api/v1/resources/{id}/availability", "/api/v1/admin/resources", "/api/v1/admin/resources/{id}",
                "/api/v1/bookings/holds", "/api/v1/bookings/{id}/confirm", "/api/v1/bookings/{id}/cancel",
                "/api/v1/bookings/mine", "/api/v1/bookings/{id}", "/api/v1/waitlist", "/api/v1/waitlist/mine",
                "/api/v1/waitlist/{id}", "/api/v1/admin/bookings", "/api/v1/admin/audit");

        assertThat(doc.get("components").get("securitySchemes").get("bearerAuth").get("scheme").asString())
                .isEqualTo("bearer");
        assertThat(doc.get("security").get(0).has("bearerAuth")).isTrue();
        JsonNode login = doc.get("paths").get("/api/v1/auth/login").get("post");
        assertThat(login.get("security").size()).as("login needs no token").isZero();
        JsonNode hold = doc.get("paths").get("/api/v1/bookings/holds").get("post");
        List<String> params = new ArrayList<>();
        hold.get("parameters").forEach(p -> params.add(p.get("name").asString()));
        assertThat(params).contains("Idempotency-Key");
    }

    @Test
    void swaggerUiIsDisabledOutsideTheLocalProfile() throws Exception {
        assertThat(get("/swagger-ui.html", null).statusCode()).isIn(403, 404);
    }
}
