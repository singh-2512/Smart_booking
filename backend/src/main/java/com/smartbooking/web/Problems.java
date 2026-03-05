package com.smartbooking.web;

import com.smartbooking.observability.CorrelationIdFilter;
import java.net.URI;
import java.util.Map;
import org.springframework.http.ProblemDetail;

/**
 * Builds {@link ProblemDetail} bodies for a {@link ProblemType}. Every body carries the
 * request's {@code correlationId} so a client-reported error can be traced in the logs.
 */
public final class Problems {

    public static final String CORRELATION_ID = "correlationId";

    private Problems() {
    }

    public static ProblemDetail of(ProblemType type, String detail, String instance) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(type.status(), detail);
        problem.setType(type.type());
        problem.setTitle(type.title());
        if (instance != null) {
            problem.setInstance(URI.create(instance));
        }
        String correlationId = CorrelationIdFilter.current();
        if (correlationId != null) {
            problem.setProperty(CORRELATION_ID, correlationId);
        }
        return problem;
    }

    public static ProblemDetail of(ProblemType type, String detail, String instance, Map<String, Object> properties) {
        ProblemDetail problem = of(type, detail, instance);
        properties.forEach(problem::setProperty);
        return problem;
    }
}
