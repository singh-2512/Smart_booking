package com.smartbooking.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Baseline HTTP security. The API is stateless (no server session) and denies
 * everything that is not explicitly opened, so a new endpoint is private until
 * it is deliberately exposed. Authentication (JWT access tokens) is added in AUTH-T001.
 *
 * Actuator runs on the separate management port, which is never routed through
 * CloudFront/ALB; only probe endpoints are reachable without credentials.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // Bearer-token API; cookie endpoints get dedicated CSRF/Origin checks in AUTH-T002.
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .headers(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .anyRequest().denyAll());
        return http.build();
    }
}
