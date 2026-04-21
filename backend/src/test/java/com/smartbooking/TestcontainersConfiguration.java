package com.smartbooking;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real PostgreSQL and Redis for integration tests (STACK-46). Image tags match
 * docker-compose.yml so tests exercise the same server versions as local development.
 * {@code @ServiceConnection} overrides the datasource and Redis connection settings.
 *
 * <p>The containers are singletons: the API-role and worker-role test contexts share one
 * database, as the two processes do in Compose and AWS, and containers start once per run.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    public static final String POSTGRES_IMAGE = "postgres:18.6-alpine3.24";
    public static final String REDIS_IMAGE = "redis:8.10.2-alpine";

    /**
     * Spring caches one application context per distinct test configuration (API, worker, rate
     * limits, tracing, photos, …) and each keeps its own 20-connection pool open, so the default
     * 100 connections ran out once a sixth context appeared ("too many clients already").
     */
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE).asCompatibleSubstituteFor("postgres"))
                    .withCommand("postgres", "-c", "max_connections=300");

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse(REDIS_IMAGE)).withExposedPorts(6379);

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return POSTGRES;
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return REDIS;
    }

}
