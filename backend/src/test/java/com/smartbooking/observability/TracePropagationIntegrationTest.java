package com.smartbooking.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.auth.AuthProperties;
import com.smartbooking.auth.EmailTokenService;
import com.smartbooking.config.AppProperties;
import com.smartbooking.messaging.NotificationQueue;
import com.smartbooking.notifications.EmailSender;
import com.smartbooking.notifications.NotificationConsumer;
import com.smartbooking.notifications.NotificationProperties;
import com.smartbooking.notifications.NotificationService;
import com.smartbooking.outbox.EventTypes;
import com.smartbooking.outbox.Outbox;
import com.smartbooking.outbox.OutboxRelay;
import com.smartbooking.support.WorkerIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Trace context survives the asynchronous hop (OBS-04): request span → outbox row → producer span
 * → SQS {@code traceparent} attribute → consumer span. Tracing is off in tests by default, so this
 * class turns it on. Boot configures W3C propagation only while tracing export is enabled, so export
 * is enabled here and the OTLP exporter itself switched off: nothing is sent anywhere.
 */
@AutoConfigureTracing
@TestPropertySource(properties = {
        "management.tracing.export.enabled=true",
        "management.otlp.tracing.export.enabled=false"})
class TracePropagationIntegrationTest extends WorkerIntegrationTest {

    private static final UUID THAMES_ROOM = UUID.fromString("00000000-0000-7000-8000-000000000004");
    private static final SqsClient sqs = testSqs();

    @Autowired
    Tracer tracer;

    @Autowired
    TracePropagation tracing;

    @Autowired
    OutboxRelay relay;

    @Autowired
    NotificationConsumer consumer;

    @Autowired
    Outbox outbox;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    EmailTokenService tokens;

    @Autowired
    AuthProperties auth;

    @Autowired
    AppProperties app;

    @Autowired
    EmailSender realSender;

    @Autowired
    NotificationQueue queue;

    @Autowired
    NotificationProperties properties;

    @Autowired
    Clock clock;

    @Autowired
    MeterRegistry meters;

    @AfterAll
    static void closeClient() {
        sqs.close();
    }

    @Test
    void theEmailIsSentInsideTheTraceOfTheRequestThatCausedIt() {
        relay.drain();
        while (consumer.receiveOnce() > 0) {
            // start from an empty queue
        }
        String email = uniqueEmail();
        UUID userId = insertUser(email, true);
        UUID bookingId = UUID.randomUUID();
        Span request = tracer.nextSpan().name("POST /api/v1/bookings/{id}/confirm").start();
        UUID eventId;
        try (Tracer.SpanInScope scope = tracer.withSpan(request)) {
            eventId = transactions.execute(s -> outbox.enqueue(EventTypes.BOOKING_CONFIRMED, "booking", bookingId,
                    Map.of("bookingId", bookingId.toString(), "resourceId", THAMES_ROOM.toString(),
                            "userId", userId.toString(), "startAt", "2030-06-09T09:00:00Z",
                            "endAt", "2030-06-09T10:00:00Z")));
        } finally {
            request.end();
        }
        String traceId = request.context().traceId();
        assertThat(jdbcTemplate.queryForObject("SELECT trace_context FROM outbox_events WHERE id = ?", String.class,
                eventId)).startsWith("00-" + traceId + "-" + request.context().spanId() + "-"); // flags vary (sampled, random)

        AtomicReference<String> sentInTrace = new AtomicReference<>();
        AtomicReference<String> sentInSpan = new AtomicReference<>();
        NotificationService service = new NotificationService(jdbcTemplate, transactionManager, tokens, auth, app,
                message -> {
                    sentInTrace.set(tracer.currentSpan().context().traceId());
                    sentInSpan.set(tracer.currentSpan().context().spanId());
                    return realSender.send(message);
                }, clock, meters);
        NotificationConsumer traced = new NotificationConsumer(sqs, queue, service, properties, json, clock, meters,
                tracing);
        assertThat(relay.drain()).isEqualTo(1);

        for (int i = 0; i < 10 && sentInTrace.get() == null; i++) {
            traced.receiveOnce();
        }

        // The envelope carries no trace id: it can only have arrived through the outbox row and the
        // SQS traceparent attribute.
        assertThat(sentInTrace.get()).isEqualTo(traceId);
        assertThat(sentInSpan.get()).isNotEqualTo(request.context().spanId());
        assertThat(mailTo(email)).hasSize(1);
    }
}
