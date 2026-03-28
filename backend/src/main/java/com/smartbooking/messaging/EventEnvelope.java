package com.smartbooking.messaging;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The SQS message body for one outbox event. Part of the message contract between the relay and
 * every consumer. {@code eventId} is the outbox row id and stays the same when an event is
 * published more than once (at-least-once delivery, OUTBOX-03), so consumers deduplicate on it.
 * Payloads carry identifiers and non-sensitive fields only (OUTBOX-08).
 */
public record EventEnvelope(
        UUID eventId,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        Instant occurredAt,
        String correlationId,
        JsonNode payload) {
}
