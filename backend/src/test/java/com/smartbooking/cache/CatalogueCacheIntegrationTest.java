package com.smartbooking.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.resources.ResourceDtos.ResourceDetail;
import com.smartbooking.resources.ResourceService;
import com.smartbooking.resources.ResourceService.ResourceChanged;
import com.smartbooking.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Cache-aside catalogue on real Redis (REDIS-01…03, REDIS-10 for the catalogue). */
class CatalogueCacheIntegrationTest extends IntegrationTest {

    @Autowired
    CatalogueCache cache;

    @Autowired
    ResourceService resources;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    CacheProperties properties;

    @Autowired
    Clock clock;

    @Autowired
    MeterRegistry meters;

    @Test
    void detailsAreServedFromRedisUntilAnAdminChangeCommits() throws Exception {
        TestUser customer = verifiedUser();
        TestUser admin = admin();
        UUID id = openResource(0);
        double hitsBefore = requests("resource", "hit");

        assertThat(name(get("/api/v1/resources/" + id, customer.token()))).startsWith("Test room");
        assertThat(name(get("/api/v1/resources/" + id, customer.token()))).startsWith("Test room");
        assertThat(requests("resource", "hit")).isEqualTo(hitsBefore + 1);

        // A change behind the application's back is invisible while the entry lives: it is a cache.
        jdbcTemplate.update("UPDATE resources SET name = 'Renamed room' WHERE id = ?", id);
        assertThat(name(get("/api/v1/resources/" + id, customer.token()))).startsWith("Test room");

        // An admin change through the API invalidates after commit.
        assertThat(post("/api/v1/admin/resources/" + id + "/disable", Map.of(), admin.token()).statusCode()).isEqualTo(200);
        assertThat(get("/api/v1/resources/" + id, customer.token()).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/admin/resources/" + id + "/enable", Map.of(), admin.token()).statusCode()).isEqualTo(200);
        assertThat(name(get("/api/v1/resources/" + id, customer.token()))).isEqualTo("Renamed room");
    }

    @Test
    void searchPagesDropADisabledResource() throws Exception {
        TestUser customer = verifiedUser();
        TestUser admin = admin();
        UUID id = openResource(0);
        String search = "/api/v1/resources?q=" + id;

        assertThat(body(get(search, customer.token())).get("totalItems").asInt()).isEqualTo(1);
        assertThat(body(get(search, customer.token())).get("totalItems").asInt()).isEqualTo(1); // cached

        post("/api/v1/admin/resources/" + id + "/disable", Map.of(), admin.token());

        assertThat(body(get(search, customer.token())).get("totalItems").asInt()).isZero();
    }

    @Test
    void invalidationWaitsForTheCommit() {
        UUID id = UUID.randomUUID();
        String generation = CatalogueCache.PREFIX + "resource:" + id + ":gen";

        transactions.executeWithoutResult(status -> {
            events.publishEvent(new ResourceChanged(id));
            assertThat(redis.opsForValue().get(generation)).isNull(); // not yet: the change is uncommitted
        });
        assertThat(redis.opsForValue().get(generation)).isEqualTo("1");

        transactions.executeWithoutResult(status -> {
            events.publishEvent(new ResourceChanged(id));
            status.setRollbackOnly();
        });
        assertThat(redis.opsForValue().get(generation)).isEqualTo("1"); // rolled back: nothing changed
    }

    @Test
    void aReaderThatLoadedBeforeTheChangeCannotPutStaleDataBack() {
        UUID id = openResource(0);
        ResourceDetail fresh = resources.detail(id, false);
        ResourceDetail stale = new ResourceDetail(id, "Stale name", fresh.description(), fresh.type(), fresh.location(),
                fresh.capacity(), fresh.amenities(), fresh.timezone(), fresh.active(), fresh.policy(),
                fresh.operatingHours(), fresh.version(), fresh.photoUrl());

        // The admin change commits and invalidates while this reader is still loading the old row.
        ResourceDetail first = cache.resource(id, () -> {
            cache.invalidate(id);
            return stale;
        });
        AtomicInteger loads = new AtomicInteger();
        ResourceDetail next = cache.resource(id, () -> {
            loads.incrementAndGet();
            return fresh;
        });

        assertThat(first.name()).isEqualTo("Stale name"); // that request saw its own read
        assertThat(loads).hasValue(1); // the next one did not get the stale entry from Redis
        assertThat(next.name()).isEqualTo(fresh.name());
    }

    @Test
    void anUnreachableRedisFallsBackToPostgresAndThenStopsTrying() {
        LettuceConnectionFactory dead = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", 1),
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build());
        dead.afterPropertiesSet();
        dead.start();
        SimpleMeterRegistry local = new SimpleMeterRegistry();
        try {
            StringRedisTemplate unreachable = new StringRedisTemplate(dead);
            CatalogueCache degraded = new CatalogueCache(unreachable, json, properties, clock, local);
            UUID id = openResource(0);
            AtomicInteger loads = new AtomicInteger();

            for (int i = 0; i < 3; i++) {
                ResourceDetail detail = degraded.resource(id, () -> {
                    loads.incrementAndGet();
                    return resources.detail(id, false);
                });
                assertThat(detail.id()).isEqualTo(id);
            }

            assertThat(loads).hasValue(3); // every request answered from PostgreSQL
            assertThat(local.counter("cache.requests", "cache", "resource", "result", "error").count()).isEqualTo(1);
            assertThat(local.counter("cache.requests", "cache", "resource", "result", "bypass").count()).isEqualTo(2);
        } finally {
            dead.destroy();
        }
    }

    private String name(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        return body(response).get("name").asString();
    }

    private double requests(String cacheName, String result) {
        var counter = meters.find("cache.requests").tags("cache", cacheName, "result", result).counter();
        return counter == null ? 0 : counter.count();
    }
}
