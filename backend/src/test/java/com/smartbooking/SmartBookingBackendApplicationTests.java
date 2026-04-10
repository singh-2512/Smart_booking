package com.smartbooking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Foundation smoke test: the application starts against real PostgreSQL and Redis,
 * Flyway migrates an empty database (DB-05), probes report UP (OBS-01) and the
 * default security posture denies unknown endpoints.
 */
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMetrics // tests disable metrics export by default; this test checks the Prometheus endpoint
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SmartBookingBackendApplicationTests {

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    int serverPort;

    @LocalManagementPort
    int managementPort;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void flywayMigratesEmptyDatabaseAndInstallsBtreeGist() {
        Integer applied = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where success", Integer.class);
        assertThat(applied).isPositive();

        Integer extension = jdbc.queryForObject(
                "select count(*) from pg_extension where extname = 'btree_gist'", Integer.class);
        assertThat(extension).isEqualTo(1);
    }

    @Test
    void livenessAndReadinessProbesAreUp() throws Exception {
        assertThat(get(managementPort, "/actuator/health/liveness").statusCode()).isEqualTo(200);

        HttpResponse<String> readiness = get(managementPort, "/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(200);
        assertThat(readiness.body()).contains("\"UP\"");
    }

    @Test
    void prometheusMetricsAreExposedOnManagementPort() throws Exception {
        HttpResponse<String> metrics = get(managementPort, "/actuator/prometheus");
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body()).contains("jvm_memory_used_bytes");
    }

    @Test
    void requestLatencyIsExportedAsAHistogramAndBusinessCountersExist() throws Exception {
        get(serverPort, "/api/v1/anything"); // at least one request so the timer exists
        String metrics = get(managementPort, "/actuator/prometheus").body();
        assertThat(metrics).contains("http_server_requests_seconds_bucket{");
        assertThat(metrics).contains("booking_conflicts_total");
    }

    @Test
    void unknownApiEndpointIsDeniedByDefault() throws Exception {
        assertThat(get(serverPort, "/api/v1/anything").statusCode()).isIn(401, 403);
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
