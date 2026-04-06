package com.smartbooking.ratelimit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Rate-limit rules under {@code app.rate-limits} (REDIS-04…10). Each rule is a token bucket:
 * {@code capacity} requests at once, refilled evenly over {@code period}.
 *
 * @param enabled turn rate limiting off (the test profile does, except in the rate-limit tests)
 * @param rules rule name → settings; names are referenced by {@link RateLimited} and controllers
 */
@Validated
@ConfigurationProperties(prefix = "app.rate-limits")
public record RateLimitProperties(boolean enabled, @NotNull Map<String, @Valid Rule> rules) {

    /**
     * @param onRedisFailure what to do when Redis cannot answer (REDIS-10)
     */
    public record Rule(@Min(1) int capacity, @NotNull Duration period, @NotNull FailurePolicy onRedisFailure) {
    }

    /** Endpoint-specific behaviour while Redis is unavailable (REDIS-10). */
    public enum FailurePolicy {
        /**
         * Allow the request. For endpoints whose correctness does not depend on the limit (holds:
         * the database decides conflicts; the limit only curbs abuse).
         */
        ALLOW,
        /**
         * Enforce a per-instance in-memory bucket at half the capacity. Not a global quota — with N
         * API instances an attacker gets up to N × half — but credential and email endpoints never
         * become unlimited. Used for login, registration and password reset.
         */
        LOCAL_FALLBACK
    }

    Rule rule(String name) {
        Rule rule = rules.get(name);
        if (rule == null) {
            throw new IllegalStateException("No rate-limit rule '" + name + "' under app.rate-limits.rules");
        }
        return rule;
    }
}
