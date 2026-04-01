package com.smartbooking.worker;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Worker job settings under {@code app.worker} (BOOK-04, IDEM-07).
 *
 * @param schedulingEnabled run the {@code @Scheduled} jobs; tests turn this off and call jobs directly
 * @param expiryInterval pause between expiry runs; bounds how long an expired hold can still be seen as
 *        held when no booking request touches its interval (a request expires it immediately, CONC-03)
 * @param expiryBatchSize holds and waitlist entries handled per run
 * @param maintenanceInterval pause between clean-up runs
 * @param cleanupBatchSize rows deleted per statement, so clean-up never holds long locks
 * @param outboxRetention how long {@code PUBLISHED} outbox rows are kept for diagnosis
 */
@Validated
@ConfigurationProperties(prefix = "app.worker")
public record WorkerProperties(
        boolean schedulingEnabled,
        @NotNull Duration expiryInterval,
        @Min(1) @Max(1000) int expiryBatchSize,
        @NotNull Duration maintenanceInterval,
        @Min(1) @Max(10000) int cleanupBatchSize,
        @NotNull Duration outboxRetention) {
}
