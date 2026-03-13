package com.smartbooking.idempotency;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code app.idempotency.*} (IDEM-07).
 *
 * @param retention how long a completed response is replayed for a repeated key
 * @param lockTimeout how long a request waits for a concurrent request with the same key
 *     before answering 409 {@code idempotency-request-in-progress}
 */
@Validated
@ConfigurationProperties(prefix = "app.idempotency")
public record IdempotencyProperties(@NotNull Duration retention, @NotNull Duration lockTimeout) {
}
