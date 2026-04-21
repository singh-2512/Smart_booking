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
    BOOKING_CONFLICT("booking-conflict", HttpStatus.CONFLICT, "The time slot is no longer available"),
    BOOKING_STATE_CONFLICT("booking-state-conflict", HttpStatus.CONFLICT, "Booking is not in a state that allows this"),
    HOLD_EXPIRED("hold-expired", HttpStatus.CONFLICT, "Hold expired"),
    CANCELLATION_WINDOW_CLOSED("cancellation-window-closed", HttpStatus.CONFLICT, "Too late to cancel"),
    IDEMPOTENCY_KEY_REUSED("idempotency-key-reused", HttpStatus.CONFLICT, "Idempotency key reused with a different request"),
    IDEMPOTENCY_REQUEST_IN_PROGRESS("idempotency-request-in-progress", HttpStatus.CONFLICT, "Request with this idempotency key is still in progress"),
    IDEMPOTENCY_KEY_INVALID("idempotency-key-invalid", HttpStatus.BAD_REQUEST, "Missing or invalid Idempotency-Key header"),
    EMAIL_NOT_VERIFIED("email-not-verified", HttpStatus.FORBIDDEN, "Email address not verified"),
    INVALID_TOKEN("invalid-token", HttpStatus.BAD_REQUEST, "Invalid or expired link"),
    RESOURCE_MODIFIED("resource-modified", HttpStatus.CONFLICT, "Resource changed concurrently"),
    WAITLIST_DUPLICATE("waitlist-duplicate", HttpStatus.CONFLICT, "Already on the waitlist"),
    WAITLIST_STATE_CONFLICT("waitlist-state-conflict", HttpStatus.CONFLICT, "Waitlist entry is not in a state that allows this"),
    SLOT_AVAILABLE("slot-available", HttpStatus.CONFLICT, "The time slot is available"),
    PAYLOAD_TOO_LARGE("payload-too-large", HttpStatus.CONTENT_TOO_LARGE, "Request body too large"),
    RATE_LIMITED("rate-limited", HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    PHOTO_INVALID("photo-invalid", HttpStatus.BAD_REQUEST, "Not a usable photograph"),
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
