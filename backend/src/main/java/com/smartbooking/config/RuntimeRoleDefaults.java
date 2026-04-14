package com.smartbooking.config;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Settings that follow from the process role and must not be left to each deployment's
 * environment. Registered in {@code META-INF/spring.factories}. For the worker:
 * <ul>
 *   <li>no OpenAPI document or Swagger UI — it serves no API;</li>
 *   <li>no Redis health check — only API beans use Redis (cache, rate limits), and in AWS the
 *       worker's security group has no route to it, so a Redis check would mark a healthy worker
 *       unready and get it replaced.</li>
 * </ul>
 */
public class RuntimeRoleDefaults implements EnvironmentPostProcessor {

    static final String SOURCE_NAME = "runtimeRoleDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (RuntimeRole.WORKER.name().equalsIgnoreCase(environment.getProperty("app.runtime.role"))) {
            environment.getPropertySources().addFirst(new MapPropertySource(SOURCE_NAME, Map.of(
                    "springdoc.api-docs.enabled", "false",
                    "springdoc.swagger-ui.enabled", "false",
                    "management.health.redis.enabled", "false",
                    "management.endpoint.health.group.readiness.include", "readinessState,db")));
        }
    }
}
