package com.smartbooking.ratelimit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applies a rate-limit rule to a controller method before it runs ({@link RateLimitInterceptor}).
 * Limits keyed by a value inside the request body (an email address) are checked in the
 * controller with {@link RateLimiter} directly.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(RateLimited.List.class)
public @interface RateLimited {

    /** Rule name under {@code app.rate-limits.rules}. */
    String value();

    By by() default By.CLIENT_ADDRESS;

    enum By {
        /** The client's address, resolved through trusted proxies only ({@link ClientAddressResolver}). */
        CLIENT_ADDRESS,
        /** The signed-in user ({@code sub} of the access token); the client address if anonymous. */
        USER
    }

    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface List {
        RateLimited[] value();
    }
}
