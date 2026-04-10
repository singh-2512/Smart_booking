package com.smartbooking.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Carries W3C trace context across the asynchronous hop (OBS-04): the API request's
 * {@code traceparent} is stored with the outbox row, the relay's producer span continues that trace
 * and sends its own {@code traceparent} as an SQS message attribute, and the notification worker's
 * consumer span continues from there. One trace therefore shows request → publish → email.
 */
@Component
public class TracePropagation {

    public static final String TRACEPARENT = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;

    public TracePropagation(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** The current span as a {@code traceparent} value, or {@code null} outside any trace. */
    public String currentTraceparent() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** Starts a span continuing {@code traceparent} (a new trace when it is null or unreadable). */
    public Span start(String name, Span.Kind kind, String traceparent) {
        Span.Builder builder = traceparent == null
                ? tracer.spanBuilder()
                : propagator.extract(Map.of(TRACEPARENT, traceparent), Map::get);
        return builder.name(name).kind(kind).start();
    }

    /** Makes {@code span} current until the returned scope is closed (log MDC included). */
    public Tracer.SpanInScope inScope(Span span) {
        return tracer.withSpan(span);
    }
}
