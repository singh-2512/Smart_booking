package com.smartbooking.outbox;

/** Event types written to the outbox and published to SQS. Part of the message contract. */
public final class EventTypes {

    public static final String BOOKING_HELD = "booking.held";
    public static final String BOOKING_CONFIRMED = "booking.confirmed";
    public static final String BOOKING_CANCELLED = "booking.cancelled";
    public static final String HOLD_EXPIRED = "booking.hold-expired";
    public static final String WAITLIST_OFFERED = "waitlist.offered";
    public static final String WAITLIST_OFFER_EXPIRED = "waitlist.offer-expired";
    public static final String EMAIL_VERIFICATION_REQUESTED = "user.email-verification-requested";
    public static final String PASSWORD_RESET_REQUESTED = "user.password-reset-requested";
    public static final String REGISTRATION_ATTEMPTED_FOR_EXISTING_ACCOUNT = "user.registration-attempt-existing";

    private EventTypes() {
    }
}
