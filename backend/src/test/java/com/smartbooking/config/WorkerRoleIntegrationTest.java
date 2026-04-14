package com.smartbooking.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.auth.EmailTokenService;
import com.smartbooking.bookings.BookingService;
import com.smartbooking.outbox.Outbox;
import com.smartbooking.security.JwtKeys;
import com.smartbooking.security.JwtTokenService;
import com.smartbooking.support.WorkerIntegrationTest;
import com.smartbooking.waitlist.WaitlistService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The worker process loads the business core but no API surface and no token keys (STACK-T002). */
class WorkerRoleIntegrationTest extends WorkerIntegrationTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    ApplicationContext context;

    @LocalServerPort
    int serverPort;

    @LocalManagementPort
    int managementPort;

    @Test
    void startsWithoutJwtKeyMaterialOrApiBeans() {
        assertThat(context.getBeanNamesForType(JwtKeys.class)).isEmpty();
        assertThat(context.getBeanNamesForType(JwtEncoder.class)).isEmpty();
        assertThat(context.getBeanNamesForType(JwtDecoder.class)).isEmpty();
        assertThat(context.getBeanNamesForType(JwtTokenService.class)).isEmpty();
        assertThat(context.getBeanNamesForType(PasswordEncoder.class)).isEmpty();
        assertThat(context.getBeanNamesForType(UserDetailsService.class)).isEmpty();
        assertThat(context.getBeansWithAnnotation(RestController.class)).isEmpty();
        assertThat(context.getBeansWithAnnotation(RestControllerAdvice.class)).isEmpty();
    }

    @Test
    void publishesNoOpenApiDocument() {
        assertThat(context.getEnvironment().getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
        assertThat(Arrays.stream(context.getBeanDefinitionNames())
                .map(context::getType)
                .filter(type -> type != null && type.getName().startsWith("org.springdoc.webmvc.api")))
                .isEmpty();
    }

    @Test
    void keepsTheBusinessCoreTheJobsNeed() {
        assertThat(context.getBean(BookingService.class)).isNotNull();
        assertThat(context.getBean(WaitlistService.class)).isNotNull();
        assertThat(context.getBean(Outbox.class)).isNotNull();
        assertThat(context.getBean(EmailTokenService.class)).isNotNull();
    }

    @Test
    void readinessDoesNotDependOnRedis() {
        // Only API beans use Redis; in AWS the worker cannot even reach it (security groups).
        assertThat(context.getEnvironment().getProperty("management.health.redis.enabled")).isEqualTo("false");
        assertThat(context.getBeanNamesForType(org.springframework.boot.health.contributor.HealthIndicator.class))
                .noneMatch(name -> name.toLowerCase().contains("redis"));
    }

    @Test
    void exposesOnlyProbesAndMetrics() throws Exception {
        assertThat(get(managementPort, "/actuator/health/readiness").statusCode()).isEqualTo(200);
        assertThat(get(serverPort, "/api/v1/resources").statusCode()).isEqualTo(403);
        assertThat(get(serverPort, "/api/v1/docs/openapi.json").statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
