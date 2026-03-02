package com.smartbooking.web;

import java.net.URI;
import java.util.Map;
import org.springframework.http.ProblemDetail;

/** Builds {@link ProblemDetail} bodies for a {@link ProblemType}. */
public final class Problems {

    private Problems() {
    }

    public static ProblemDetail of(ProblemType type, String detail, String instance) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(type.status(), detail);
        problem.setType(type.type());
        problem.setTitle(type.title());
        if (instance != null) {
            problem.setInstance(URI.create(instance));
        }
        return problem;
    }

    public static ProblemDetail of(ProblemType type, String detail, String instance, Map<String, Object> properties) {
        ProblemDetail problem = of(type, detail, instance);
        properties.forEach(problem::setProperty);
        return problem;
    }
}
