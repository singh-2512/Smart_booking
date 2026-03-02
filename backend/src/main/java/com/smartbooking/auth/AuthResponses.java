package com.smartbooking.auth;

import com.smartbooking.users.UserResponse;

/** Response bodies of the auth endpoints. */
public final class AuthResponses {

    private AuthResponses() {
    }

    /** Same body for new and already-registered emails, so the response reveals nothing (SEC-17). */
    public record RegistrationAccepted(String message) {
        static final RegistrationAccepted INSTANCE = new RegistrationAccepted(
                "If this email address can be registered, the account is ready. Sign in to continue; "
                        + "you will be asked to verify your email address before booking.");
    }

    /** OAuth2-style token response (RFC 6749 section 5.1 field names). */
    public record TokenResponse(String accessToken, String tokenType, long expiresIn, UserResponse user) {
    }
}
