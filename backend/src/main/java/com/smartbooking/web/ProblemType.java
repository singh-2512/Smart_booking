package com.smartbooking.web;

import java.net.URI;
import org.springframework.http.HttpStatus;

/**
 * Stable Problem Details types (API-03, RFC 9457). The {@code type} is a relative URI
 * that clients may switch on; titles are human-readable and may change, types may not.
 */
public enum ProblemType {
    VALIDATION_ERROR("validation-error", HttpStatus.BAD_REQUEST, "Request validation failed"),
    MALFORMED_REQUEST("malformed-request", HttpStatus.BAD_REQUEST, "Malformed request"),
    WEAK_PASSWORD("weak-password", HttpStatus.BAD_REQUEST, "Password does not meet the policy"),
    INVALID_CREDENTIALS("invalid-credentials", HttpStatus.UNAUTHORIZED, "Invalid email or password"),
    AUTHENTICATION_REQUIRED("authentication-required", HttpStatus.UNAUTHORIZED, "Authentication required"),
    ACCESS_DENIED("access-denied", HttpStatus.FORBIDDEN, "Access denied"),
    NOT_FOUND("not-found", HttpStatus.NOT_FOUND, "Resource not found"),
    METHOD_NOT_ALLOWED("method-not-allowed", HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),
    BOOKING_WINDOW_INVALID("booking-window-invalid", HttpStatus.UNPROCESSABLE_CONTENT,
            "Requested time cannot be booked"),
    PAYLOAD_TOO_LARGE("payload-too-large", HttpStatus.CONTENT_TOO_LARGE, "Request body too large"),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    INTERNAL_ERROR("internal-error", HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");

    private final URI type;
    private final HttpStatus status;
    private final String title;

    ProblemType(String slug, HttpStatus status, String title) {
        this.type = URI.create("/problems/" + slug);
        this.status = status;
        this.title = title;
    }

    public URI type() {
        return type;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }
}
