package com.smartbooking.config;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Settings that follow from the process role and must not be left to each deployment's
 * environment. The worker serves no API, so it never publishes an OpenAPI document or the
 * Swagger UI, whatever the environment says. Registered in {@code META-INF/spring.factories}.
 */
public class RuntimeRoleDefaults implements EnvironmentPostProcessor {

    static final String SOURCE_NAME = "runtimeRoleDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (RuntimeRole.WORKER.name().equalsIgnoreCase(environment.getProperty("app.runtime.role"))) {
            environment.getPropertySources().addFirst(new MapPropertySource(SOURCE_NAME, Map.of(
                    "springdoc.api-docs.enabled", "false",
                    "springdoc.swagger-ui.enabled", "false")));
        }
    }
}
