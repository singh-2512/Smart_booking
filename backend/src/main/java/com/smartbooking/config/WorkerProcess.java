package com.smartbooking.config;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * Marks a bean that exists only in the worker process ({@code APP_RUNTIME_ROLE=WORKER}): the
 * outbox relay, the notification consumer and scheduled expiry jobs (STACK-16). The API process
 * never runs these jobs, so scaling the API never multiplies background work.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@ConditionalOnProperty(prefix = "app.runtime", name = "role", havingValue = "WORKER")
public @interface WorkerProcess {
}
