package com.smartbooking.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Application-specific configuration under the {@code app} prefix.
 * Validated at startup so a missing or malformed value stops the process with a
 * message naming the property, instead of failing later on first use (LOCAL-04).
 */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @NotNull @Valid Runtime runtime,
        @NotNull @Valid Web web) {

    public record Runtime(
            /* Set through APP_RUNTIME_ROLE: API or WORKER. */
            @NotNull RuntimeRole role) {
    }

    public record Web(
            /* Public origin the browser uses, e.g. http://localhost:5173 or https://app.example.com. */
            @NotBlank String publicOrigin,
            /* Largest accepted request body (SEC-08); JSON documents here are small. */
            @NotNull DataSize maxRequestBody,
            /* CIDRs of our own proxies (nginx locally, the ALB subnets in AWS); X-Forwarded-For is read only from these (REDIS-07). */
            @NotNull List<String> trustedProxies,
            /* Secret CloudFront sends as X-Origin-Verify; when it matches, CloudFront-Viewer-Address is the client. Blank: unused. */
            String originVerifySecret) {
    }
}
