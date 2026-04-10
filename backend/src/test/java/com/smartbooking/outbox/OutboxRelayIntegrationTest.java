package com.smartbooking.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.messaging.EventEnvelope;
import com.smartbooking.messaging.SqsEventPublisher;
import com.smartbooking.observability.CorrelationIdFilter;
import com.smartbooking.observability.TracePropagation;
import com.smartbooking.support.WorkerIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import tools.jackson.databind.JsonNode;

/** Outbox relay against real PostgreSQL and ElasticMQ (OUTBOX-02/03/07, TEST-10, TEST-13). */
class OutboxRelayIntegrationTest extends WorkerIntegrationTest {

    private static final SqsClient sqs = testSqs();

    @Autowired
    OutboxRelay relay;

    @Autowired
    Outbox outbox;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    Clock clock;

    @Autowired
    MeterRegistry meters;

    @Autowired
    SqsEventPublisher sqsPublisher;

    @Autowired
    TracePropagation tracing;

    @BeforeEach
    void publishEverythingAlreadyDue() {
        // Rows left by other test classes sharing the database must not count as this test's work.
        relay.drain();
    }

    @AfterAll
    static void closeClient() {
        sqs.close();
    }

    @Test
    void publishesDueEventsToSqsAndMarksThemPublished() {
        UUID bookingId = UUID.randomUUID();
        UUID eventId = enqueue(EventTypes.BOOKING_CONFIRMED, bookingId, "corr-" + bookingId);

        assertThat(relay.drain()).isEqualTo(1);

        Map<String, Object> row = row(eventId);
        assertThat(row.get("status")).isEqualTo("PUBLISHED");
        assertThat(row.get("published_at")).isNotNull();
        assertThat(row.get("attempts")).isEqualTo(1);
        assertThat(row.get("leased_by")).isNull();
        assertThat(row.get("lease_expires_at")).isNull();

        List<Message> messages = receive(Set.of(eventId), 1);
        assertThat(messages).hasSize(1);
        EventEnvelope envelope = json.readValue(messages.getFirst().body(), EventEnvelope.class);
        assertThat(envelope.eventType()).isEqualTo(EventTypes.BOOKING_CONFIRMED);
        assertThat(envelope.aggregateType()).isEqualTo("booking");
        assertThat(envelope.aggregateId()).isEqualTo(bookingId);
        assertThat(envelope.correlationId()).isEqualTo("corr-" + bookingId);
        assertThat(envelope.occurredAt()).isNotNull();
        assertThat(envelope.payload().get("bookingId").asString()).isEqualTo(bookingId.toString());
        assertThat(messages.getFirst().messageAttributes().get("eventType").stringValue())
                .isEqualTo(EventTypes.BOOKING_CONFIRMED);
    }

    @Test
    void failedPublicationIsRetriedWithBackoffAndParkedAfterTheLastAttempt() {
        OutboxProperties twoAttempts = new OutboxProperties(Duration.ofMillis(500), 50, Duration.ofSeconds(30), 2,
                Duration.ofSeconds(2), Duration.ofSeconds(8));
        OutboxRelay failing = new OutboxRelay(jdbcTemplate, json, event -> {
            throw new IllegalStateException("SQS unavailable");
        }, twoAttempts, clock, meters, tracing, "failing-relay");
        UUID eventId = enqueue(EventTypes.BOOKING_CANCELLED, UUID.randomUUID(), null);
        double failuresBefore = meters.counter("outbox.publish.failures").count();

        Instant before = Instant.now();
        assertThat(failing.drain()).isZero();

        Map<String, Object> afterFirst = row(eventId);
        assertThat(afterFirst.get("status")).isEqualTo("PENDING");
        assertThat(afterFirst.get("attempts")).isEqualTo(1);
        assertThat((String) afterFirst.get("last_error")).isEqualTo("IllegalStateException: SQS unavailable");
        assertThat(afterFirst.get("leased_by")).isNull();
        // First retry after 1–2 s (equal jitter over the 2 s initial delay); not claimable before that.
        Instant availableAt = ((Timestamp) afterFirst.get("available_at")).toInstant();
        assertThat(availableAt).isBetween(before.plusMillis(900), Instant.now().plusSeconds(2));
        assertThat(failing.claim()).extracting(OutboxRelay.ClaimedEvent::id).doesNotContain(eventId);

        jdbcTemplate.update("UPDATE outbox_events SET available_at = ? WHERE id = ?", at(0), eventId);
        assertThat(failing.drain()).isZero();

        Map<String, Object> parked = row(eventId);
        assertThat(parked.get("status")).isEqualTo("FAILED");
        assertThat(parked.get("attempts")).isEqualTo(2);
        assertThat(parked.get("published_at")).isNull();
        assertThat(meters.counter("outbox.publish.failures").count()).isEqualTo(failuresBefore + 2);
        // A parked event is never picked up again without an operator.
        assertThat(relay.drain()).isZero();
        assertThat(row(eventId).get("status")).isEqualTo("FAILED");
    }

    @Test
    void eventsOfACrashedRelayArePublishedAfterItsLeaseExpires() {
        UUID eventId = enqueue(EventTypes.HOLD_EXPIRED, UUID.randomUUID(), null);
        // A relay claimed the row and died before publishing: its lease ran out a second ago.
        jdbcTemplate.update("""
                UPDATE outbox_events SET status = 'IN_FLIGHT', leased_by = 'crashed-relay', attempts = 1,
                       lease_expires_at = ? WHERE id = ?""", at(-1), eventId);

        assertThat(relay.drain()).isEqualTo(1);

        Map<String, Object> row = row(eventId);
        assertThat(row.get("status")).isEqualTo("PUBLISHED");
        assertThat(row.get("attempts")).isEqualTo(2);
        assertThat(receive(Set.of(eventId), 1)).hasSize(1);
    }

    @Test
    void aLiveLeaseOfAnotherRelayIsNotTaken() {
        UUID eventId = enqueue(EventTypes.BOOKING_HELD, UUID.randomUUID(), null);
        jdbcTemplate.update("""
                UPDATE outbox_events SET status = 'IN_FLIGHT', leased_by = 'busy-relay', attempts = 1,
                       lease_expires_at = ? WHERE id = ?""", at(60), eventId);
        try {
            assertThat(relay.drain()).isZero();

            Map<String, Object> row = row(eventId);
            assertThat(row.get("status")).isEqualTo("IN_FLIGHT");
            assertThat(row.get("leased_by")).isEqualTo("busy-relay");
            assertThat(row.get("attempts")).isEqualTo(1);
        } finally {
            jdbcTemplate.update("UPDATE outbox_events SET lease_expires_at = ? WHERE id = ?", at(-1), eventId);
        }
    }

    @Test
    void aResultIsDiscardedWhenAnotherRelayTookTheLeaseMeanwhile() {
        UUID eventId = enqueue(EventTypes.WAITLIST_OFFERED, UUID.randomUUID(), null);
        double lostBefore = meters.counter("outbox.leases.lost").count();
        // The SQS call outlives the lease: another relay reclaims the row while we wait for SQS.
        OutboxRelay slow = new OutboxRelay(jdbcTemplate, json, event -> jdbcTemplate.update("""
                UPDATE outbox_events SET leased_by = 'other-relay', lease_expires_at = ?
                WHERE id = ?""", at(30), event.eventId()), relayProperties(), clock, meters, tracing, "slow-relay");

        slow.drain();

        Map<String, Object> row = row(eventId);
        assertThat(row.get("status")).isEqualTo("IN_FLIGHT");
        assertThat(row.get("leased_by")).isEqualTo("other-relay");
        assertThat(meters.counter("outbox.leases.lost").count()).isEqualTo(lostBefore + 1);
        jdbcTemplate.update("UPDATE outbox_events SET lease_expires_at = ? WHERE id = ?", at(-1), eventId);
    }

    @Test
    void concurrentRelaysPublishEveryEventExactlyOnce() throws Exception {
        Set<UUID> ids = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            ids.add(enqueue(EventTypes.BOOKING_HELD, UUID.randomUUID(), null));
        }
        List<Callable<Integer>> relays = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            OutboxRelay instance = new OutboxRelay(jdbcTemplate, json, sqsPublisher,
                    new OutboxProperties(Duration.ofMillis(500), 10, Duration.ofSeconds(30), 12,
                            Duration.ofSeconds(1), Duration.ofMinutes(5)),
                    clock, meters, tracing, "relay-" + i);
            relays.add(instance::drain);
        }
        int total = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            for (Future<Integer> result : pool.invokeAll(relays)) {
                total += result.get();
            }
        }
        // Each relay drains at most 20 batches of 10; drain the rest single-threaded.
        total += relay.drain();

        assertThat(total).isEqualTo(200);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE id = ANY(?) AND status = 'PUBLISHED' AND attempts = 1",
                Integer.class, (Object) ids.toArray(UUID[]::new))).isEqualTo(200);
        // Ask for one more than expected: a duplicate would show up as a 201st message.
        List<Message> messages = receive(ids, 201);
        Set<UUID> received = new HashSet<>();
        messages.forEach(m -> received.add(json.readValue(m.body(), EventEnvelope.class).eventId()));
        assertThat(messages).hasSize(200);
        assertThat(received).isEqualTo(ids);
    }

    /**
     * A time relative to the application clock. Never the database's now(): the relay compares with
     * the JVM clock, and the container's clock may be a little ahead of the host's.
     */
    private Timestamp at(int secondsFromNow) {
        return Timestamp.from(clock.instant().plusSeconds(secondsFromNow));
    }

    private OutboxProperties relayProperties() {
        return new OutboxProperties(Duration.ofMillis(500), 50, Duration.ofSeconds(30), 12, Duration.ofSeconds(1),
                Duration.ofMinutes(5));
    }

    private UUID enqueue(String type, UUID aggregateId, String correlationId) {
        if (correlationId != null) {
            MDC.put(CorrelationIdFilter.MDC_KEY, correlationId);
        }
        try {
            return transactions.execute(status ->
                    outbox.enqueue(type, "booking", aggregateId, Map.of("bookingId", aggregateId.toString())));
        } finally {
            MDC.remove(CorrelationIdFilter.MDC_KEY);
        }
    }

    private Map<String, Object> row(UUID id) {
        return jdbcTemplate.queryForMap("""
                SELECT status, attempts, available_at, lease_expires_at, leased_by, published_at, last_error
                FROM outbox_events WHERE id = ?""", id);
    }

    private List<Message> receive(Set<UUID> eventIds, int wanted) {
        Duration timeout = wanted > eventIds.size() ? Duration.ofSeconds(20) : Duration.ofSeconds(30);
        return receiveMatching(sqs, QUEUE, message -> {
            JsonNode body = json.readTree(message.body());
            return eventIds.contains(UUID.fromString(body.get("eventId").asString()));
        }, wanted, timeout);
    }
}
