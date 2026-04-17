package com.smartbooking.config;

import io.lettuce.core.ClientOptions;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Redis client behaviour during an outage (REDIS-10).
 *
 * <p>By default Lettuce queues commands while it reconnects, so with Redis down every cache read
 * and rate-limit check waited out the full command timeout (2 s) before the fail-open paths ran —
 * measured in the k6 Redis-failure run: catalogue p95 ≈ 2 s. Rejecting commands while disconnected
 * makes them fail at once: the cache falls back to PostgreSQL and the limiter applies its failure
 * policy immediately. Reconnection still happens in the background.
 */
@Configuration
public class RedisConfig {

    @Bean
    LettuceClientOptionsBuilderCustomizer failFastWhileDisconnected() {
        return options -> options
                .autoReconnect(true)
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
    }
}
