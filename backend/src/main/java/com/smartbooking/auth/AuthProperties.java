package com.smartbooking.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code app.auth.*}: refresh-cookie sessions, email tokens and administrator bootstrap.
 *
 * @param refresh refresh-token lifetime, reuse grace period and cookie settings
 * @param verificationTokenTtl lifetime of an email-verification link
 * @param resetTokenTtl lifetime of a password-reset link
 * @param adminBootstrap optional first administrator, created at API start-up (AUTH-14)
 */
@Validated
@ConfigurationProperties(prefix = "app.auth")
public record AuthProperties(
        @NotNull @Valid Refresh refresh,
        @NotNull Duration verificationTokenTtl,
        @NotNull Duration resetTokenTtl,
        @NotNull @Valid AdminBootstrap adminBootstrap) {

    /**
     * @param ttl sliding lifetime of a refresh token; each refresh issues a new one
     * @param reuseGrace a rotated token presented again within this window is treated as a benign
     *     race (two tabs refreshing at once) and rejected without revoking the session
     * @param cookieName name of the HttpOnly refresh cookie
     * @param cookieSecure {@code Secure} attribute; browsers accept it on http://localhost too
     */
    public record Refresh(@NotNull Duration ttl, @NotNull Duration reuseGrace, @NotBlank String cookieName,
            boolean cookieSecure) {
    }

    /** Both blank = no bootstrap. Never a default password (AUTH-14). */
    public record AdminBootstrap(String email, String password, String displayName) {

        public boolean enabled() {
            return email != null && !email.isBlank() && password != null && !password.isBlank();
        }
    }
}
