package com.smartbooking.security;

import com.smartbooking.config.ApiProcess;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * HTTP security. The API is stateless and authenticates every request with a bearer
 * access token (OAuth2 resource server, JWT). Rules are deny-by-default: an endpoint is
 * reachable only if a rule below opens it.
 *
 * Actuator runs on the separate management port, which is never routed through
 * CloudFront/ALB; only probe and metrics endpoints are reachable without credentials.
 */
@ApiProcess
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, ProblemSecurityHandlers problems) throws Exception {
        http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // Bearer-token API; cookie endpoints get dedicated CSRF/Origin checks in AUTH-T002.
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .headers(Customizer.withDefaults())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(problems.authenticationEntryPoint())
                        .accessDeniedHandler(problems.accessDeniedHandler()))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(problems.authenticationEntryPoint())
                        .accessDeniedHandler(problems.accessDeniedHandler()))
                .authorizeHttpRequests(auth -> auth
                        // Error dispatches render the original failure; they must not be re-authorised.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        // Public auth endpoints. refresh/logout authenticate with the refresh cookie and
                        // are protected by CsrfGuard; resend-verification needs a bearer token.
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login",
                                "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/auth/verify-email",
                                "/api/v1/auth/forgot-password", "/api/v1/auth/reset-password").permitAll()
                        // The OpenAPI document is public (it describes, never grants, access); the UI is local only.
                        .requestMatchers(HttpMethod.GET, "/api/v1/docs/**", "/swagger-ui.html", "/swagger-ui/**").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/**").authenticated()
                        .anyRequest().denyAll());
        return http.build();
    }

    /** Maps the {@code roles} claim to {@code ROLE_*} authorities; the principal name is the user id ({@code sub}). */
    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(JwtTokenService.ROLES_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }
}
