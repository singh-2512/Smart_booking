package com.smartbooking.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI document (API-04), served at {@code /api/v1/docs/openapi.json}. Bearer JWT is the
 * default security requirement; public endpoints override it with an empty requirement.
 * Error responses are described from the Problem Details handlers (RFC 9457).
 */
@ApiProcess
@Configuration
public class OpenApiConfig {

    static final String BEARER = "bearerAuth";

    @Bean
    OpenAPI smartBookingOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Smart Booking Platform API")
                        .version("v1")
                        .description("""
                                Reservations for meeting rooms, coworking spaces and sports facilities.
                                Times are ISO-8601 instants with an explicit offset; intervals are half-open [start, end).
                                Errors are application/problem+json with a stable `type` (see /problems/*) and a `correlationId`.
                                Mutations of holds require an `Idempotency-Key` header."""))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Access token from POST /api/v1/auth/login or /api/v1/auth/refresh (15 minutes).")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
