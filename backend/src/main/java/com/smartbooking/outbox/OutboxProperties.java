package com.smartbooking.outbox;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Outbox relay settings under {@code app.outbox} (OUTBOX-02, OUTBOX-07).
 *
 * @param pollInterval pause between polls when the outbox is drained
 * @param batchSize rows claimed per statement
 * @param lease how long a claimed row belongs to one relay; a crashed relay's rows become claimable after it
 * @param maxAttempts publication attempts before a row is parked as {@code FAILED} for an operator
 * @param backoffInitial delay after the first failed attempt; doubles per attempt
 * @param backoffMax upper bound for the delay
 */
@Validated
@ConfigurationProperties(prefix = "app.outbox")
public record OutboxProperties(
        @NotNull Duration pollInterval,
        @Min(1) @Max(500) int batchSize,
        @NotNull Duration lease,
        @Min(1) int maxAttempts,
        @NotNull Duration backoffInitial,
        @NotNull Duration backoffMax) {

    /** Exponential backoff with "equal jitter": between half and all of the capped exponential delay. */
    Duration backoff(int attempts, double random) {
        long initial = backoffInitial.toMillis();
        long capped = Math.min(backoffMax.toMillis(), initial * (1L << Math.min(attempts - 1, 30)));
        long half = capped / 2;
        return Duration.ofMillis(half + (long) ((capped - half) * random));
    }
}
