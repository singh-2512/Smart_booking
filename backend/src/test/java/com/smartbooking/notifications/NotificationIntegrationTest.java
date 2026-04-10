package com.smartbooking.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.auth.AuthProperties;
import com.smartbooking.auth.EmailTokenService;
import com.smartbooking.config.AppProperties;
import com.smartbooking.messaging.EventEnvelope;
import com.smartbooking.messaging.NotificationQueue;
import com.smartbooking.messaging.SqsEventPublisher;
import com.smartbooking.observability.TracePropagation;
import com.smartbooking.outbox.EventTypes;
import com.smartbooking.outbox.Outbox;
import com.smartbooking.outbox.OutboxRelay;
import com.smartbooking.support.WorkerIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Outbox → SQS → notification worker → SMTP (Mailpit), end to end on real infrastructure
 * (OUTBOX-04…08, TEST-10, TEST-31 SQS retry).
 */
class NotificationIntegrationTest extends WorkerIntegrationTest {

    /** Thames Room, London (seed data). */
    private static final UUID THAMES_ROOM = UUID.fromString("00000000-0000-7000-8000-000000000004");
    private static final Pattern VERIFY_LINK = Pattern.compile("/verify-email\\?token=(\\S+)");

    private static final SqsClient sqs = testSqs();

    @Autowired
    OutboxRelay relay;

    @Autowired
    NotificationConsumer consumer;

    @Autowired
    Outbox outbox;

    @Autowired
    SqsEventPublisher publisher;

    @Autowired
    EmailTokenService tokens;

    @Autowired
    EmailSender realSender;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    AuthProperties auth;

    @Autowired
    AppProperties app;

    @Autowired
    NotificationProperties properties;

    @Autowired
    NotificationQueue queue;

    @Autowired
    Clock clock;

    @Autowired
    MeterRegistry meters;

    @Autowired
    TracePropagation tracing;

    @BeforeEach
    void emptyTheQueue() {
        // Publish and process whatever other test classes left behind, so each test starts clean.
        relay.drain();
        while (consumer.receiveOnce() > 0) {
            // keep going
        }
    }

    @AfterAll
    static void closeClient() {
        sqs.close();
    }

    @Test
    void confirmationIsEmailedWithTimesInTheResourceZone() {
        String email = uniqueEmail();
        UUID userId = insertUser(email, true);
        UUID bookingId = UUID.randomUUID();
        // 4 June 2030 09:00–10:00 UTC = 10:00–11:00 in London (BST, UTC+1).
        UUID eventId = enqueue(EventTypes.BOOKING_CONFIRMED, bookingId, booking(bookingId, userId,
                "2030-06-04T09:00:00Z", "2030-06-04T10:00:00Z"));

        deliver(eventId);

        List<Mail> mails = mailTo(email);
        assertThat(mails).hasSize(1);
        assertThat(mails.getFirst().subject()).isEqualTo("Booking confirmed: Thames Room, Tue 4 Jun 2030");
        assertThat(mails.getFirst().text())
                .contains("Hi Ana Tester")
                .contains("Tue 4 Jun 2030, 10:00–11:00 GMT+01:00 (Europe/London)")
                .contains(app.web().publicOrigin() + "/bookings/" + bookingId);
        Map<String, Object> delivery = delivery(eventId);
        assertThat(delivery.get("status")).isEqualTo("SENT");
        assertThat(delivery.get("template")).isEqualTo("booking-confirmed");
        assertThat(delivery.get("attempts")).isEqualTo(1);
        assertThat(delivery.get("recipient_user_id")).isEqualTo(userId);
        assertThat(delivery.get("provider_message_id")).isNotNull();
    }

    @Test
    void aDuplicatedEventIsEmailedOnce() {
        String email = uniqueEmail();
        UUID userId = insertUser(email, true);
        UUID bookingId = UUID.randomUUID();
        UUID eventId = enqueue(EventTypes.BOOKING_CANCELLED, bookingId, booking(bookingId, userId,
                "2030-06-05T09:00:00Z", "2030-06-05T10:00:00Z"));
        relay.drain();
        // The relay crashed after SQS accepted the message and published it again (OUTBOX-03).
        publisher.publish(envelope(eventId, EventTypes.BOOKING_CANCELLED, bookingId,
                booking(bookingId, userId, "2030-06-05T09:00:00Z", "2030-06-05T10:00:00Z")));
        double duplicatesBefore = processed(EventTypes.BOOKING_CANCELLED, "duplicate");

        consumeUntilEmpty();

        assertThat(mailTo(email)).hasSize(1);
        assertThat(delivery(eventId).get("attempts")).isEqualTo(1);
        assertThat(processed(EventTypes.BOOKING_CANCELLED, "duplicate")).isEqualTo(duplicatesBefore + 1);
    }

    @Test
    void verificationEmailCarriesAWorkingSingleUseLinkThatNeverPassedThroughSqs() {
        String email = uniqueEmail();
        UUID userId = insertUser(email, false);
        UUID eventId = enqueue(EventTypes.EMAIL_VERIFICATION_REQUESTED, userId, Map.of("userId", userId.toString()));
        // The event itself names the user only (OUTBOX-08).
        assertThat(jdbcTemplate.queryForObject("SELECT payload::text FROM outbox_events WHERE id = ?", String.class,
                eventId)).isEqualTo("{\"userId\": \"" + userId + "\"}");

        deliver(eventId);

        List<Mail> mails = mailTo(email);
        assertThat(mails).hasSize(1);
        assertThat(mails.getFirst().subject()).isEqualTo("Confirm your email address");
        assertThat(mails.getFirst().text()).contains("expires in 24 hours");
        Matcher link = VERIFY_LINK.matcher(mails.getFirst().text());
        assertThat(link.find()).isTrue();
        String token = URLDecoder.decode(link.group(1), StandardCharsets.UTF_8);

        Optional<UUID> first = transactions.execute(s -> tokens.consume(EmailTokenService.Purpose.EMAIL_VERIFICATION, token));
        Optional<UUID> second = transactions.execute(s -> tokens.consume(EmailTokenService.Purpose.EMAIL_VERIFICATION, token));
        assertThat(first).contains(userId);
        assertThat(second).isEmpty();
    }

    @Test
    void nothingIsSentWhenThereIsNothingToSay() {
        String email = uniqueEmail();
        UUID verified = insertUser(email, true);
        UUID bookingId = UUID.randomUUID();
        UUID verification = enqueue(EventTypes.EMAIL_VERIFICATION_REQUESTED, verified,
                Map.of("userId", verified.toString()));
        UUID expiredHold = enqueue(EventTypes.HOLD_EXPIRED, bookingId, booking(bookingId, verified,
                "2030-06-06T09:00:00Z", "2030-06-06T10:00:00Z"));
        UUID unknownUser = UUID.randomUUID();
        UUID missingRecipient = enqueue(EventTypes.BOOKING_CONFIRMED, bookingId, booking(bookingId, unknownUser,
                "2030-06-06T09:00:00Z", "2030-06-06T10:00:00Z"));

        deliver(verification, expiredHold, missingRecipient);

        assertThat(mailTo(email)).isEmpty();
        assertThat(delivery(verification)).containsEntry("status", "SKIPPED").containsEntry("last_error", "email already verified");
        assertThat(delivery(expiredHold)).containsEntry("status", "SKIPPED").containsEntry("template", "none");
        assertThat(delivery(missingRecipient)).containsEntry("status", "SKIPPED")
                .containsEntry("last_error", "recipient not found");
        assertThat(delivery(missingRecipient).get("recipient_user_id")).isNull();
    }

    @Test
    void aMessageThatKeepsFailingMovesToTheDeadLetterQueueAfterFiveReceives() {
        String email = uniqueEmail();
        UUID userId = insertUser(email, true);
        UUID bookingId = UUID.randomUUID();
        UUID eventId = enqueue(EventTypes.BOOKING_CONFIRMED, bookingId, booking(bookingId, userId,
                "2030-06-07T09:00:00Z", "2030-06-07T10:00:00Z"));
        relay.drain();
        NotificationConsumer failing = consumerWith(message -> {
            throw new IllegalStateException("SMTP 451 try again later");
        });

        for (int i = 0; i < 10 && attempts(eventId) < 5; i++) {
            failing.receiveOnce();
        }
        // The sixth receive finds nothing: SQS moved the message to the dead-letter queue.
        failing.receiveOnce();

        assertThat(delivery(eventId)).containsEntry("status", "FAILED").containsEntry("attempts", 5)
                .containsEntry("last_error", "IllegalStateException: SMTP 451 try again later");
        assertThat(receiveMatching(sqs, DEAD_LETTER_QUEUE, m -> m.body().contains(eventId.toString()), 1,
                Duration.ofSeconds(10))).hasSize(1);
        assertThat(mailTo(email)).isEmpty();
    }

    @Test
    void aTransientProviderFailureIsRetriedUntilTheEmailIsSent() {
        String email = uniqueEmail();
        UUID userId = insertUser(email, true);
        UUID bookingId = UUID.randomUUID();
        UUID eventId = enqueue(EventTypes.BOOKING_HELD, bookingId, booking(bookingId, userId,
                "2030-06-08T09:00:00Z", "2030-06-08T10:00:00Z"));
        relay.drain();
        AtomicInteger calls = new AtomicInteger();
        NotificationConsumer flaky = consumerWith(message -> {
            if (calls.incrementAndGet() <= 2) {
                throw new IllegalStateException("connection reset");
            }
            return realSender.send(message);
        });

        for (int i = 0; i < 10 && !"SENT".equals(status(eventId)); i++) {
            flaky.receiveOnce();
        }

        assertThat(delivery(eventId)).containsEntry("status", "SENT").containsEntry("attempts", 3);
        List<Mail> mails = mailTo(email);
        assertThat(mails).hasSize(1);
        assertThat(mails.getFirst().subject()).isEqualTo("Hold placed: Thames Room, Sat 8 Jun 2030");
        assertThat(mails.getFirst().text()).contains("Confirm before Sat 8 Jun 2030, 10:10 GMT+01:00 (Europe/London)");
    }

    // ------------------------------------------------------------------ helpers

    private NotificationConsumer consumerWith(EmailSender sender) {
        NotificationService service = new NotificationService(jdbcTemplate, transactionManager, tokens, auth, app,
                sender, clock, meters);
        return new NotificationConsumer(sqs, queue, service, properties, json, clock, meters, tracing);
    }

    private static Map<String, Object> booking(UUID bookingId, UUID userId, String start, String end) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("bookingId", bookingId.toString());
        payload.put("resourceId", THAMES_ROOM.toString());
        payload.put("userId", userId.toString());
        payload.put("startAt", start);
        payload.put("endAt", end);
        payload.put("holdExpiresAt", Instant.parse(start).plus(Duration.ofMinutes(10)).toString());
        return payload;
    }

    private UUID enqueue(String type, UUID aggregateId, Map<String, ?> payload) {
        return transactions.execute(s -> outbox.enqueue(type, type.startsWith("user.") ? "user" : "booking",
                aggregateId, payload));
    }

    private EventEnvelope envelope(UUID eventId, String type, UUID aggregateId, Map<String, ?> payload) {
        return new EventEnvelope(eventId, type, "booking", aggregateId, Instant.now(), null, json.valueToTree(payload));
    }

    /** Relays and consumes until every given event has a final delivery state. */
    private void deliver(UUID... eventIds) {
        relay.drain();
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline)) {
            boolean done = true;
            for (UUID id : eventIds) {
                String status = status(id);
                done &= "SENT".equals(status) || "SKIPPED".equals(status);
            }
            if (done) {
                return;
            }
            consumer.receiveOnce();
        }
        throw new AssertionError("Events not delivered within 30 s");
    }

    private void consumeUntilEmpty() {
        while (consumer.receiveOnce() > 0) {
            // keep going
        }
    }

    private String status(UUID eventId) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT status FROM notification_deliveries WHERE event_id = ?", String.class, eventId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private int attempts(UUID eventId) {
        List<Integer> rows = jdbcTemplate.queryForList(
                "SELECT attempts FROM notification_deliveries WHERE event_id = ?", Integer.class, eventId);
        return rows.isEmpty() ? 0 : rows.getFirst();
    }

    private Map<String, Object> delivery(UUID eventId) {
        return jdbcTemplate.queryForMap("""
                SELECT status, template, attempts, recipient_user_id, provider_message_id, last_error
                FROM notification_deliveries WHERE event_id = ?""", eventId);
    }

    private double processed(String type, String outcome) {
        var counter = meters.find("notifications.processed").tags("type", type, "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }
}
