package com.smartbooking.cache;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.resources.ResourceDtos.ResourceDetail;
import com.smartbooking.resources.ResourceDtos.ResourceSummary;
import com.smartbooking.web.PageResponse;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

/**
 * Cache-aside for the public resource catalogue: resource details and search pages
 * (REDIS-01…03). Availability is never cached — it contains bookings, and Redis must never decide
 * whether a reservation exists (STACK-47, REDIS-09).
 *
 * <p><b>Generations instead of deletes.</b> Every key embeds a generation number: one per resource
 * for details, one global for search pages. Invalidation increments the generation after the
 * admin transaction commits. A reader that loaded the old row just before the commit writes it
 * under the <em>old</em> generation, which nobody reads any more — so the classic cache-aside race
 * (stale value written back after the delete) cannot serve stale data. Old entries simply expire.
 *
 * <p><b>Redis failures</b> never fail a request: the value is loaded from PostgreSQL, the error is
 * counted, and the cache is bypassed for {@code bypass-after-failure} so requests do not each wait
 * for the Redis timeout (REDIS-10: the catalogue fails open — it is a cache, not a control).
 */
@Component
@ApiProcess
public class CatalogueCache {

    private static final Logger log = LoggerFactory.getLogger(CatalogueCache.class);
    /** Bump when a cached DTO changes shape, so a deployment never reads the previous format. */
    static final String PREFIX = "sb:v1:";
    static final String CATALOGUE_GENERATION = PREFIX + "catalogue:gen";

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final CacheProperties properties;
    private final Clock clock;
    private final MeterRegistry meters;
    private final JavaType searchPage;
    private volatile Instant bypassUntil = Instant.EPOCH;

    public CatalogueCache(StringRedisTemplate redis, JsonMapper json, CacheProperties properties, Clock clock,
            MeterRegistry meters) {
        this.redis = redis;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
        this.meters = meters;
        this.searchPage = json.getTypeFactory().constructParametricType(PageResponse.class, ResourceSummary.class);
    }

    public ResourceDetail resource(UUID id, Supplier<ResourceDetail> loader) {
        return read("resource", () -> PREFIX + "resource:" + id + ":g" + generation(resourceGeneration(id)),
                json.constructType(ResourceDetail.class), properties.resourceTtl(), loader);
    }

    /** {@code query} identifies the page: criteria, page number, size and sort. */
    public PageResponse<ResourceSummary> search(String query, Supplier<PageResponse<ResourceSummary>> loader) {
        return read("catalogue", () -> PREFIX + "catalogue:g" + generation(CATALOGUE_GENERATION) + ":" + sha256(query),
                searchPage, properties.catalogueTtl(), loader);
    }

    /** Called after an admin change has committed: new readers move to new keys. */
    public void invalidate(UUID resourceId) {
        try {
            redis.opsForValue().increment(resourceGeneration(resourceId));
            redis.opsForValue().increment(CATALOGUE_GENERATION);
        } catch (RuntimeException e) {
            // Entries of the old generation stay readable until their TTL (≤ resource-ttl): bounded staleness.
            meters.counter("cache.invalidation.failures").increment();
            log.error("Catalogue cache invalidation failed for resource {}; stale for at most {}: {}", resourceId,
                    properties.resourceTtl(), e.getMessage());
        }
    }

    private <T> T read(String cache, Supplier<String> key, JavaType type, Duration ttl, Supplier<T> loader) {
        if (!properties.enabled()) {
            return loader.get();
        }
        if (clock.instant().isBefore(bypassUntil)) {
            count(cache, "bypass");
            return loader.get();
        }
        String cacheKey;
        String cached;
        try {
            cacheKey = key.get();
            cached = redis.opsForValue().get(cacheKey);
        } catch (RuntimeException e) {
            return failOpen(cache, e, loader);
        }
        if (cached != null) {
            try {
                T value = json.readValue(cached, type);
                count(cache, "hit");
                return value;
            } catch (JacksonException e) {
                log.warn("Unreadable {} cache entry {}; reloading", cache, cacheKey);
            }
        }
        count(cache, "miss");
        T value = loader.get();
        try {
            redis.opsForValue().set(cacheKey, json.writeValueAsString(value), ttl);
        } catch (RuntimeException e) {
            markFailure(cache, e);
        }
        return value;
    }

    private <T> T failOpen(String cache, RuntimeException error, Supplier<T> loader) {
        markFailure(cache, error);
        return loader.get();
    }

    private void markFailure(String cache, RuntimeException error) {
        count(cache, "error");
        bypassUntil = clock.instant().plus(properties.bypassAfterFailure());
        log.warn("Redis unavailable for the {} cache, reading PostgreSQL for {}: {}", cache,
                properties.bypassAfterFailure(), error.getMessage());
    }

    private void count(String cache, String result) {
        meters.counter("cache.requests", "cache", cache, "result", result).increment();
    }

    private long generation(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    private static String resourceGeneration(UUID id) {
        return PREFIX + "resource:" + id + ":gen";
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
