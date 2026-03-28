package com.smartbooking.notifications;

import com.smartbooking.auth.AuthProperties;
import com.smartbooking.auth.EmailTokenService;
import com.smartbooking.config.AppProperties;
import com.smartbooking.config.WorkerProcess;
import com.smartbooking.messaging.EventEnvelope;
import com.smartbooking.notifications.EmailTemplates.Place;
import com.smartbooking.notifications.EmailTemplates.Recipient;
import com.smartbooking.outbox.EventTypes;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Turns one event into at most one email (OUTBOX-04, OUTBOX-06, OUTBOX-08).
 *
 * <p><b>Deduplication.</b> Inside one transaction: insert the delivery row for
 * {@code (event id, EMAIL)} if it does not exist, then lock it with {@code FOR UPDATE SKIP LOCKED}.
 * A row that is already {@code SENT} or {@code SKIPPED} means a duplicate message — nothing is
 * sent. A row locked by another consumer means a copy is being handled right now ({@link Outcome#BUSY}).
 * Otherwise the email is sent while the lock is held and the outcome is recorded in the same
 * transaction.
 *
 * <p><b>Remaining duplicate window</b> (documented, not hidden): if the provider accepts the email
 * and the process dies or the database fails before the commit, the delivery row rolls back and
 * SQS redelivers the message, so the email is sent again. SMTP and SES offer no idempotency key
 * that would close this window.
 *
 * <p><b>Links with tokens.</b> Events carry only the user id. The raw verification or reset token
 * is created here, in its own committed transaction just before sending, and exists only in the
 * email (and as a hash in the database) — never in the outbox, SQS or logs.
 */
@Service
@WorkerProcess
public class NotificationService {

    /** What happened to one message. */
    public enum Outcome {
        SENT, SKIPPED, DUPLICATE, BUSY, FAILED
    }

    private static final String CHANNEL = "EMAIL";
    private static final int MAX_ERROR_LENGTH = 1000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TransactionTemplate separateTransaction;
    private final EmailTokenService tokens;
    private final AuthProperties auth;
    private final String origin;
    private final EmailSender sender;
    private final Clock clock;
    private final MeterRegistry meters;

    public NotificationService(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
            EmailTokenService tokens, AuthProperties auth, AppProperties app, EmailSender sender, Clock clock,
            MeterRegistry meters) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.separateTransaction = new TransactionTemplate(transactionManager);
        this.separateTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tokens = tokens;
        this.auth = auth;
        this.origin = app.web().publicOrigin().replaceAll("/+$", "");
        this.sender = sender;
        this.clock = clock;
        this.meters = meters;
    }

    public Outcome handle(EventEnvelope event) {
        Outcome outcome = transactions.execute(status -> deliver(event));
        meters.counter("notifications.processed", "type", event.eventType(), "outcome",
                outcome.name().toLowerCase()).increment();
        return outcome;
    }

    private Outcome deliver(EventEnvelope event) {
        Instant now = clock.instant();
        UUID recipientId = uuid(event.payload(), "userId");
        jdbc.update("""
                INSERT INTO notification_deliveries (id, event_id, event_type, channel, template, recipient_user_id,
                                                     status, attempts, created_at, updated_at)
                SELECT ?, ?, ?, ?, ?, (SELECT id FROM users WHERE id = ?), 'PENDING', 0, ?, ?
                ON CONFLICT (event_id, channel) DO NOTHING
                """, UUID.randomUUID(), event.eventId(), event.eventType(), CHANNEL, template(event.eventType()),
                recipientId, Timestamp.from(now), Timestamp.from(now));
        List<String> locked = jdbc.queryForList("""
                SELECT status FROM notification_deliveries WHERE event_id = ? AND channel = ?
                FOR UPDATE SKIP LOCKED""", String.class, event.eventId(), CHANNEL);
        if (locked.isEmpty()) {
            return Outcome.BUSY;
        }
        if (locked.getFirst().equals("SENT") || locked.getFirst().equals("SKIPPED")) {
            return Outcome.DUPLICATE;
        }
        Optional<EmailMessage> message;
        try {
            message = compose(event);
        } catch (Skip skip) {
            record(event, "SKIPPED", null, skip.getMessage(), now);
            return Outcome.SKIPPED;
        }
        if (message.isEmpty()) {
            record(event, "SKIPPED", null, "no email for this event type", now);
            return Outcome.SKIPPED;
        }
        try {
            String providerId = sender.send(message.get());
            record(event, "SENT", providerId, null, clock.instant());
            return Outcome.SENT;
        } catch (RuntimeException e) {
            record(event, "FAILED", null, truncate(e.getClass().getSimpleName() + ": " + e.getMessage()),
                    clock.instant());
            return Outcome.FAILED;
        }
    }

    private void record(EventEnvelope event, String status, String providerId, String note, Instant at) {
        jdbc.update("""
                UPDATE notification_deliveries
                SET status = ?, attempts = attempts + ?, provider_message_id = ?, last_error = ?, updated_at = ?,
                    sent_at = CASE WHEN ? = 'SENT' THEN ?::timestamptz END
                WHERE event_id = ? AND channel = ?
                """, status, status.equals("SKIPPED") ? 0 : 1, providerId, note, Timestamp.from(at), status,
                Timestamp.from(at), event.eventId(), CHANNEL);
    }

    private Optional<EmailMessage> compose(EventEnvelope event) {
        JsonNode p = event.payload();
        return switch (event.eventType()) {
            case EventTypes.BOOKING_HELD -> Optional.of(EmailTemplates.holdPlaced(recipient(p), place(p),
                    instant(p, "startAt"), instant(p, "endAt"), instant(p, "holdExpiresAt"),
                    origin + "/bookings/" + text(p, "bookingId")));
            case EventTypes.BOOKING_CONFIRMED -> Optional.of(EmailTemplates.bookingConfirmed(recipient(p), place(p),
                    instant(p, "startAt"), instant(p, "endAt"), origin + "/bookings/" + text(p, "bookingId")));
            case EventTypes.BOOKING_CANCELLED -> Optional.of(EmailTemplates.bookingCancelled(recipient(p), place(p),
                    instant(p, "startAt"), instant(p, "endAt")));
            case EventTypes.WAITLIST_OFFERED -> Optional.of(EmailTemplates.waitlistOffer(recipient(p), place(p),
                    instant(p, "startAt"), instant(p, "endAt"), instant(p, "offerExpiresAt"), origin + "/waitlist"));
            case EventTypes.WAITLIST_OFFER_EXPIRED -> Optional.of(EmailTemplates.waitlistOfferExpired(recipient(p),
                    place(p), instant(p, "startAt"), instant(p, "endAt")));
            case EventTypes.EMAIL_VERIFICATION_REQUESTED -> {
                Recipient to = unverifiedRecipient(p);
                String token = issue(EmailTokenService.Purpose.EMAIL_VERIFICATION, to.id());
                yield Optional.of(EmailTemplates.verifyEmail(to, origin + "/verify-email?token=" + encode(token),
                        auth.verificationTokenTtl()));
            }
            case EventTypes.PASSWORD_RESET_REQUESTED -> {
                Recipient to = recipient(p);
                String token = issue(EmailTokenService.Purpose.PASSWORD_RESET, to.id());
                yield Optional.of(EmailTemplates.resetPassword(to, origin + "/reset-password?token=" + encode(token),
                        auth.resetTokenTtl()));
            }
            case EventTypes.REGISTRATION_ATTEMPTED_FOR_EXISTING_ACCOUNT -> Optional.of(EmailTemplates.existingAccount(
                    recipient(p), origin + "/login", origin + "/forgot-password"));
            // A hold expiring needs no email of its own; an expired waitlist offer has waitlist.offer-expired.
            default -> Optional.empty();
        };
    }

    /** The template name stored with the delivery, for support and metrics. */
    static String template(String eventType) {
        return switch (eventType) {
            case EventTypes.BOOKING_HELD -> "hold-placed";
            case EventTypes.BOOKING_CONFIRMED -> "booking-confirmed";
            case EventTypes.BOOKING_CANCELLED -> "booking-cancelled";
            case EventTypes.WAITLIST_OFFERED -> "waitlist-offer";
            case EventTypes.WAITLIST_OFFER_EXPIRED -> "waitlist-offer-expired";
            case EventTypes.EMAIL_VERIFICATION_REQUESTED -> "verify-email";
            case EventTypes.PASSWORD_RESET_REQUESTED -> "reset-password";
            case EventTypes.REGISTRATION_ATTEMPTED_FOR_EXISTING_ACCOUNT -> "existing-account";
            default -> "none";
        };
    }

    private String issue(EmailTokenService.Purpose purpose, UUID userId) {
        // Committed before the email leaves, so a delivered link never refers to a rolled-back token.
        return separateTransaction.execute(status -> tokens.issue(purpose, userId));
    }

    private Recipient recipient(JsonNode payload) {
        UUID id = uuid(payload, "userId");
        List<Recipient> found = id == null ? List.of() : jdbc.query(
                "SELECT id, email, display_name FROM users WHERE id = ?",
                (rs, n) -> new Recipient(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), id);
        if (found.isEmpty()) {
            throw new Skip("recipient not found");
        }
        return found.getFirst();
    }

    private Recipient unverifiedRecipient(JsonNode payload) {
        Recipient to = recipient(payload);
        Boolean verified = jdbc.queryForObject("SELECT email_verified_at IS NOT NULL FROM users WHERE id = ?",
                Boolean.class, to.id());
        if (Boolean.TRUE.equals(verified)) {
            throw new Skip("email already verified");
        }
        return to;
    }

    private Place place(JsonNode payload) {
        UUID id = uuid(payload, "resourceId");
        List<Place> found = id == null ? List.of() : jdbc.query(
                "SELECT name, location, timezone FROM resources WHERE id = ?",
                (rs, n) -> new Place(rs.getString(1), rs.getString(2), ZoneId.of(rs.getString(3))), id);
        if (found.isEmpty()) {
            throw new Skip("resource not found");
        }
        return found.getFirst();
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            throw new Skip("event payload has no " + field);
        }
        return value.asString();
    }

    private static UUID uuid(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        return value == null || value.isNull() ? null : UUID.fromString(value.asString());
    }

    private static Instant instant(JsonNode payload, String field) {
        return Instant.parse(text(payload, field));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String truncate(String message) {
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    /** The event is valid but there is nothing to send (recipient gone, already verified, …). */
    private static final class Skip extends RuntimeException {
        Skip(String reason) {
            super(reason, null, false, false);
        }
    }
}
