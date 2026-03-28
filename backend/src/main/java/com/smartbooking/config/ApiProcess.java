package com.smartbooking.config;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * Marks a bean that exists only in the API process ({@code APP_RUNTIME_ROLE=API}): controllers,
 * HTTP filters, the security filter chain, token signing and password hashing (STACK-16, SEC-11).
 * The worker process never creates these beans, so it needs no JWT signing key.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@ConditionalOnProperty(prefix = "app.runtime", name = "role", havingValue = "API")
public @interface ApiProcess {
}
