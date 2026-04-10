package com.smartbooking.messaging;

import com.smartbooking.config.WorkerProcess;
import com.smartbooking.observability.TracePropagation;
import com.smartbooking.outbox.EventPublisher;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import tools.jackson.databind.json.JsonMapper;

/** Publishes outbox events to the notification queue (OUTBOX-02 step 2). */
@Component
@WorkerProcess
public class SqsEventPublisher implements EventPublisher {

    public static final String EVENT_TYPE_ATTRIBUTE = "eventType";
    public static final String CORRELATION_ID_ATTRIBUTE = "correlationId";

    private final SqsClient sqs;
    private final NotificationQueue queue;
    private final JsonMapper json;
    private final TracePropagation tracing;

    public SqsEventPublisher(SqsClient sqs, NotificationQueue queue, JsonMapper json, TracePropagation tracing) {
        this.sqs = sqs;
        this.queue = queue;
        this.json = json;
        this.tracing = tracing;
    }

    @Override
    public void publish(EventEnvelope event) {
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        attributes.put(EVENT_TYPE_ATTRIBUTE, text(event.eventType()));
        if (event.correlationId() != null) {
            attributes.put(CORRELATION_ID_ATTRIBUTE, text(event.correlationId()));
        }
        String traceparent = tracing.currentTraceparent(); // the relay's producer span (OBS-04)
        if (traceparent != null) {
            attributes.put(TracePropagation.TRACEPARENT, text(traceparent));
        }
        sqs.sendMessage(request -> request
                .queueUrl(queue.url())
                .messageBody(json.writeValueAsString(event))
                .messageAttributes(attributes));
    }

    private static MessageAttributeValue text(String value) {
        return MessageAttributeValue.builder().dataType("String").stringValue(value).build();
    }
}
