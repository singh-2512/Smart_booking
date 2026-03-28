package com.smartbooking.security;

import com.smartbooking.config.WorkerProcess;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * HTTP security for the worker. The worker has no business endpoints; its only HTTP surface is
 * the probe and metrics endpoints used by Compose/ECS health checks and Prometheus. Everything
 * else is denied, and no authentication mechanism (bearer tokens, basic, form login) exists.
 */
@Configuration
@WorkerProcess
public class WorkerSecurityConfig {

    @Bean
    SecurityFilterChain workerSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // no state-changing endpoints
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .anyRequest().denyAll());
        return http.build();
    }
}
