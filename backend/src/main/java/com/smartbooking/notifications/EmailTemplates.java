package com.smartbooking.notifications;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/**
 * Plain-text email content. Pure functions of their inputs, so wording and time formatting are
 * unit tested without a mail server. Times are always shown in the resource's time zone with an
 * explicit label, as in the UI (UI-04): a booking at 10:00 in London is "10:00 GMT (Europe/London)".
 */
public final class EmailTemplates {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.UK);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.UK);

    private EmailTemplates() {
    }

    /** The person an email goes to. */
    public record Recipient(UUID id, String email, String name) {
    }

    /** The resource a booking or waitlist email is about. */
    public record Place(String name, String location, ZoneId zone) {
    }

    public static EmailMessage holdPlaced(Recipient to, Place place, Instant start, Instant end, Instant holdExpiresAt,
            String bookingUrl) {
        return new EmailMessage(to.email(), "Hold placed: " + place.name() + ", " + date(start, place.zone()), """
                Hi %s,

                We are holding %s (%s) for you:
                %s

                Confirm before %s, or the hold is released for others.
                %s
                """.formatted(to.name(), place.name(), place.location(), range(start, end, place.zone()),
                time(holdExpiresAt, place.zone()), bookingUrl) + footer());
    }

    public static EmailMessage bookingConfirmed(Recipient to, Place place, Instant start, Instant end,
            String bookingUrl) {
        return new EmailMessage(to.email(), "Booking confirmed: " + place.name() + ", " + date(start, place.zone()), """
                Hi %s,

                Your booking is confirmed.

                %s (%s)
                %s

                Details and cancellation: %s
                """.formatted(to.name(), place.name(), place.location(), range(start, end, place.zone()), bookingUrl)
                + footer());
    }

    public static EmailMessage bookingCancelled(Recipient to, Place place, Instant start, Instant end) {
        return new EmailMessage(to.email(), "Booking cancelled: " + place.name() + ", " + date(start, place.zone()), """
                Hi %s,

                This booking has been cancelled:

                %s (%s)
                %s

                If you did not expect this, contact the space administrator.
                """.formatted(to.name(), place.name(), place.location(), range(start, end, place.zone())) + footer());
    }

    public static EmailMessage waitlistOffer(Recipient to, Place place, Instant start, Instant end,
            Instant offerExpiresAt, String waitlistUrl) {
        return new EmailMessage(to.email(), "A slot opened up: " + place.name() + ", " + date(start, place.zone()), """
                Hi %s,

                The time you were waiting for is free, and we are holding it for you:

                %s (%s)
                %s

                Accept before %s, or it goes to the next person on the waitlist.
                %s
                """.formatted(to.name(), place.name(), place.location(), range(start, end, place.zone()),
                time(offerExpiresAt, place.zone()), waitlistUrl) + footer());
    }

    public static EmailMessage waitlistOfferExpired(Recipient to, Place place, Instant start, Instant end) {
        return new EmailMessage(to.email(), "Waitlist offer expired: " + place.name(), """
                Hi %s,

                The offer for this slot was not accepted in time and has been released:

                %s (%s)
                %s
                """.formatted(to.name(), place.name(), place.location(), range(start, end, place.zone())) + footer());
    }

    public static EmailMessage verifyEmail(Recipient to, String link, Duration validFor) {
        return new EmailMessage(to.email(), "Confirm your email address", """
                Hi %s,

                Confirm your email address to start booking:
                %s

                The link works once and expires in %s.
                """.formatted(to.name(), link, describe(validFor)) + footer());
    }

    public static EmailMessage resetPassword(Recipient to, String link, Duration validFor) {
        return new EmailMessage(to.email(), "Reset your password", """
                Hi %s,

                Someone asked to reset the password for this account. To choose a new password, open:
                %s

                The link works once and expires in %s. If you did not ask for this, ignore this email;
                your password stays the same.
                """.formatted(to.name(), link, describe(validFor)) + footer());
    }

    public static EmailMessage existingAccount(Recipient to, String signInUrl, String resetUrl) {
        return new EmailMessage(to.email(), "Sign-up attempt with your email address", """
                Hi %s,

                Someone tried to create a new account with this email address, which already has one.
                If it was you, sign in instead: %s
                Forgotten your password? %s

                If it was not you, no action is needed.
                """.formatted(to.name(), signInUrl, resetUrl) + footer());
    }

    /** "Tue 27 Oct 2026, 10:00–11:00 GMT (Europe/London)"; the date is repeated if the range crosses midnight. */
    static String range(Instant start, Instant end, ZoneId zone) {
        ZonedDateTime from = start.atZone(zone);
        ZonedDateTime to = end.atZone(zone);
        String endText = from.toLocalDate().equals(to.toLocalDate()) ? TIME.format(to)
                : DATE.format(to) + ", " + TIME.format(to);
        return DATE.format(from) + ", " + TIME.format(from) + "–" + endText + " " + zoneLabel(start, zone);
    }

    static String time(Instant instant, ZoneId zone) {
        ZonedDateTime local = instant.atZone(zone);
        return DATE.format(local) + ", " + TIME.format(local) + " " + zoneLabel(instant, zone);
    }

    private static String date(Instant instant, ZoneId zone) {
        return DATE.format(instant.atZone(zone));
    }

    /** "GMT (Europe/London)", "GMT+01:00 (Europe/London)" — the offset at that instant, so DST is explicit. */
    static String zoneLabel(Instant instant, ZoneId zone) {
        ZoneOffset offset = zone.getRules().getOffset(instant);
        return (offset.getTotalSeconds() == 0 ? "GMT" : "GMT" + offset.getId()) + " (" + zone.getId() + ")";
    }

    private static String describe(Duration duration) {
        long hours = duration.toHours();
        if (hours >= 1 && duration.toMinutesPart() == 0) {
            return hours == 1 ? "1 hour" : hours + " hours";
        }
        long minutes = duration.toMinutes();
        return minutes == 1 ? "1 minute" : minutes + " minutes";
    }

    private static String footer() {
        return "\n-- \nSmart Booking. You receive this email because of activity on your account.\n";
    }
}
