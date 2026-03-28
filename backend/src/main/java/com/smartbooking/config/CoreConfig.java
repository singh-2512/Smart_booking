package com.smartbooking.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Beans shared by both processes. */
@Configuration
public class CoreConfig {

    /** One clock for all business time, so tests can reason about "now" and nothing calls Instant.now() ad hoc. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
