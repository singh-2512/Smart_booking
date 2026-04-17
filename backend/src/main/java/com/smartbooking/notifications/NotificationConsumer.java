package com.smartbooking.notifications;

import com.smartbooking.config.WorkerProcess;
import com.smartbooking.messaging.EventEnvelope;
import com.smartbooking.messaging.NotificationQueue;
import com.smartbooking.notifications.NotificationService.Outcome;
import com.smartbooking.observability.CorrelationIdFilter;
import com.smartbooking.observability.TracePropagation;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the notification queue and hands each event to {@link NotificationService} (OUTBOX-04, OUTBOX-06).
 *
 * <p>A message is deleted only once its outcome is final (sent, skipped or a duplicate). Otherwise
 * it is left on the queue with a growing visibility delay (30 s, 60 s, 120 s, …); after the queue's
 * maximum receive count (5) SQS moves it to the dead-letter queue, whose depth is exported as
 * {@code notifications.dlq.depth} for alerting. Unreadable messages take the same path.
 *
 * <p>Throughput: the messages of one receive (up to 10) are processed in parallel on virtual threads,
 * and while batches come back full the queue is drained without waiting for the next poll. The
 * first version handled one batch sequentially per poll — ~33 messages/s, measured after the k6
 * runs had queued 72 000 events, which held a new verification email back for half an hour.
 * Parallel copies of one event are safe: the delivery row lock lets only one of them send.
 */
@Component
@WorkerProcess
public class NotificationConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);
    private static final Duration DLQ_REFRESH = Duration.ofSeconds(60);
    private static final int BATCH = 10; // SQS maximum per receive
    /** Bounds one poll so the depth gauges and shutdown are not starved during a long backlog. */
    private static final int MAX_BATCHES_PER_POLL = 200;

    private final SqsClient sqs;
    private final NotificationQueue queue;
    private final NotificationQueue deadLetters;
    private final NotificationService notifications;
    private final NotificationProperties properties;
    private final JsonMapper json;
    private final Clock clock;
    private final TracePropagation tracing;
    private final AtomicLong dlqDepth = new AtomicLong();
    private final AtomicLong queueDepth = new AtomicLong();
    private volatile Instant dlqCheckedAt = Instant.EPOCH;

    @Autowired
    public NotificationConsumer(SqsClient sqs, NotificationQueue queue, NotificationService notifications,
            NotificationProperties properties, JsonMapper json, Clock clock, MeterRegistry meters,
            TracePropagation tracing) {
        this.sqs = sqs;
        this.queue = queue;
        this.deadLetters = new NotificationQueue(sqs, properties.deadLetterQueue());
        this.notifications = notifications;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        this.tracing = tracing;
        Gauge.builder("notifications.dlq.depth", dlqDepth, AtomicLong::get)
                .description("Messages in the notification dead-letter queue (refreshed every 60 s)")
                .register(meters);
        Gauge.builder("notifications.queue.depth", queueDepth, AtomicLong::get)
                .description("Messages waiting in the notification queue (refreshed every 60 s)")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${app.notifications.poll-interval}")
    public void poll() {
        try {
            for (int batch = 0; batch < MAX_BATCHES_PER_POLL && receiveOnce() == BATCH; batch++) {
                // full batch: more are waiting
            }
            refreshDepths();
        } catch (SdkException e) {
            log.warn("Notification queue unavailable: {}", e.getMessage());
        }
    }

    /** One receive call (long poll); processes what arrived. Returns the number of messages received. */
    public int receiveOnce() {
        List<Message> messages = sqs.receiveMessage(request -> request
                        .queueUrl(queue.url())
                        .maxNumberOfMessages(BATCH)
                        .waitTimeSeconds((int) properties.receiveWait().toSeconds())
                        .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                        .messageAttributeNames(TracePropagation.TRACEPARENT))
                .messages();
        if (messages.size() == 1) {
            process(messages.getFirst());
        } else if (!messages.isEmpty()) {
            // One transaction and SMTP/SES call per message, concurrently (each holds one DB connection).
            try (ExecutorService parallel = Executors.newVirtualThreadPerTaskExecutor()) {
                messages.forEach(message -> parallel.submit(() -> processLogged(message)));
            }
        }
        return messages.size();
    }

    /** For the parallel path: a failure (e.g. SQS unreachable on delete) must be logged, not lost in a future. */
    private void processLogged(Message message) {
        try {
            process(message);
        } catch (RuntimeException e) {
            log.warn("Notification message {} not processed; SQS will redeliver it: {}", message.messageId(),
                    e.getMessage());
        }
    }

    private void process(Message message) {
        int receiveCount = Integer.parseInt(message.attributes()
                .getOrDefault(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, "1"));
        EventEnvelope event;
        try {
            event = json.readValue(message.body(), EventEnvelope.class);
        } catch (JacksonException e) {
            log.error("Unreadable notification message {} (receive {}); it will reach the dead-letter queue",
                    message.messageId(), receiveCount);
            retryLater(message, receiveCount);
            return;
        }
        if (event.correlationId() != null) {
            MDC.put(CorrelationIdFilter.MDC_KEY, event.correlationId());
        }
        var traceparent = message.messageAttributes().get(TracePropagation.TRACEPARENT);
        Span span = tracing.start("notification " + event.eventType(), Span.Kind.CONSUMER,
                        traceparent == null ? null : traceparent.stringValue())
                .tag("messaging.system", "aws_sqs").tag("outbox.event_id", event.eventId().toString())
                .tag("messaging.receive_count", Integer.toString(receiveCount));
        try (Tracer.SpanInScope scope = tracing.inScope(span)) {
            Outcome outcome = notifications.handle(event);
            span.tag("notification.outcome", outcome.name().toLowerCase());
            switch (outcome) {
                case SENT, SKIPPED, DUPLICATE -> delete(message);
                case FAILED -> {
                    log.warn("Notification for event {} ({}) failed on receive {}; SQS will redeliver it",
                            event.eventId(), event.eventType(), receiveCount);
                    retryLater(message, receiveCount);
                }
                case BUSY -> retryLater(message, receiveCount);
            }
        } catch (DataAccessException e) {
            span.error(e);
            log.warn("Notification for event {} not processed (database): {}", event.eventId(),
                    e.getMostSpecificCause().getMessage());
            retryLater(message, receiveCount);
        } finally {
            span.end();
            MDC.remove(CorrelationIdFilter.MDC_KEY);
        }
    }

    private void delete(Message message) {
        sqs.deleteMessage(request -> request.queueUrl(queue.url()).receiptHandle(message.receiptHandle()));
    }

    private void retryLater(Message message, int receiveCount) {
        int seconds = (int) properties.retryDelay(receiveCount).toSeconds();
        sqs.changeMessageVisibility(request -> request.queueUrl(queue.url())
                .receiptHandle(message.receiptHandle()).visibilityTimeout(seconds));
    }

    private void refreshDepths() {
        Instant now = clock.instant();
        if (Duration.between(dlqCheckedAt, now).compareTo(DLQ_REFRESH) < 0) {
            return;
        }
        dlqDepth.set(depth(deadLetters));
        queueDepth.set(depth(queue));
        dlqCheckedAt = now;
    }

    private long depth(NotificationQueue target) {
        String depth = sqs.getQueueAttributes(request -> request.queueUrl(target.url())
                        .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                .attributes().get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES);
        return depth == null ? 0 : Long.parseLong(depth);
    }
}
