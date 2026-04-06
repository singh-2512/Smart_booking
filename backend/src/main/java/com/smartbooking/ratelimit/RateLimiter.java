package com.smartbooking.ratelimit;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.ratelimit.RateLimitProperties.FailurePolicy;
import com.smartbooking.ratelimit.RateLimitProperties.Rule;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Distributed token-bucket rate limiting in Redis (REDIS-04, REDIS-05, REDIS-08, REDIS-10).
 * One Lua script reads, refills, takes a token and writes the bucket atomically, so concurrent
 * requests on several API instances can never overspend a bucket.
 *
 * <p>Identities are hashed before they become keys ({@code sb:rl:<rule>:<sha256>}): Redis never holds
 * email addresses or IP addresses in clear text.
 */
@Component
@ApiProcess
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    private static final int MAX_LOCAL_BUCKETS = 10_000;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> TOKEN_BUCKET =
            RedisScript.of(new ClassPathResource("ratelimit/token_bucket.lua"), List.class);

    private final StringRedisTemplate redis;
    private final RateLimitProperties properties;
    private final MeterRegistry meters;
    private final Map<String, LocalBucket> localBuckets = new ConcurrentHashMap<>();

    public RateLimiter(StringRedisTemplate redis, RateLimitProperties properties, MeterRegistry meters) {
        this.redis = redis;
        this.properties = properties;
        this.meters = meters;
    }

    /** The outcome of one check. {@code retryAfter} is zero when allowed. */
    public record Decision(boolean allowed, long remaining, Duration retryAfter) {
    }

    /** Takes one token from the bucket of {@code identity} under {@code ruleName}. */
    public Decision check(String ruleName, String identity) {
        if (!properties.enabled()) {
            return new Decision(true, Long.MAX_VALUE, Duration.ZERO);
        }
        Rule rule = properties.rule(ruleName);
        String key = "sb:rl:" + ruleName + ":" + sha256(identity);
        Decision decision;
        try {
            List<?> result = redis.execute(TOKEN_BUCKET, List.of(key), Integer.toString(rule.capacity()),
                    Long.toString(rule.period().toMillis()));
            decision = new Decision(number(result.get(0)) == 1, number(result.get(1)),
                    Duration.ofMillis(number(result.get(2))));
        } catch (RuntimeException e) {
            decision = whenRedisFails(ruleName, rule, key, e);
        }
        meters.counter("ratelimit.decisions", "rule", ruleName, "outcome", decision.allowed() ? "allowed" : "limited")
                .increment();
        return decision;
    }

    private Decision whenRedisFails(String ruleName, Rule rule, String key, RuntimeException error) {
        meters.counter("ratelimit.redis.failures", "rule", ruleName, "policy", rule.onRedisFailure().name())
                .increment();
        log.warn("Rate limiter cannot reach Redis for rule {} ({}): {}", ruleName, rule.onRedisFailure(),
                error.getMessage());
        if (rule.onRedisFailure() == FailurePolicy.ALLOW) {
            return new Decision(true, 0, Duration.ZERO);
        }
        if (localBuckets.size() > MAX_LOCAL_BUCKETS) {
            localBuckets.clear(); // bounded memory during a long outage; buckets restart full
        }
        int capacity = Math.max(1, rule.capacity() / 2);
        return localBuckets.computeIfAbsent(key, k -> new LocalBucket(capacity, rule.period())).take();
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** In-memory token bucket for {@link FailurePolicy#LOCAL_FALLBACK}; per instance only. */
    private static final class LocalBucket {
        private final int capacity;
        private final double ratePerNano;
        private double tokens;
        private long updatedAt;

        LocalBucket(int capacity, Duration period) {
            this.capacity = capacity;
            this.ratePerNano = capacity / (double) period.toNanos();
            this.tokens = capacity;
            this.updatedAt = System.nanoTime();
        }

        synchronized Decision take() {
            long now = System.nanoTime();
            tokens = Math.min(capacity, tokens + (now - updatedAt) * ratePerNano);
            updatedAt = now;
            if (tokens >= 1) {
                tokens -= 1;
                return new Decision(true, (long) tokens, Duration.ZERO);
            }
            return new Decision(false, 0, Duration.ofNanos((long) Math.ceil((1 - tokens) / ratePerNano)));
        }
    }
}
