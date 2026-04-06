package com.smartbooking.cache;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Catalogue cache settings under {@code app.cache} (REDIS-01…03).
 *
 * @param enabled turn the cache off entirely (every read goes to PostgreSQL)
 * @param resourceTtl lifetime of a cached resource detail; bounds staleness if an invalidation is lost
 * @param catalogueTtl lifetime of a cached search page
 * @param bypassAfterFailure after a Redis error, skip the cache for this long instead of paying the
 *        Redis timeout on every request (a minimal circuit breaker)
 */
@Validated
@ConfigurationProperties(prefix = "app.cache")
public record CacheProperties(
        boolean enabled,
        @NotNull Duration resourceTtl,
        @NotNull Duration catalogueTtl,
        @NotNull Duration bypassAfterFailure) {
}
