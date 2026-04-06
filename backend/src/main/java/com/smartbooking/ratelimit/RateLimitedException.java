package com.smartbooking.ratelimit;

import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.time.Duration;
import java.util.Map;

/** 429 with {@code Retry-After} (whole seconds, at least 1). */
public class RateLimitedException extends ApiException {

    private final long retryAfterSeconds;

    public RateLimitedException(Duration retryAfter) {
        this(Math.max(1, (retryAfter.toMillis() + 999) / 1000));
    }

    private RateLimitedException(long seconds) {
        super(ProblemType.RATE_LIMITED, "Too many requests. Try again in " + seconds + " s.",
                Map.of("retryAfterSeconds", seconds));
        this.retryAfterSeconds = seconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
