package com.smartbooking.web;

import java.util.List;
import java.util.Map;

/**
 * A business-level failure that maps to one {@link ProblemType}. The message becomes the
 * problem {@code detail} and must be safe to show to the client.
 */
public class ApiException extends RuntimeException {

    private final ProblemType problemType;
    private final transient Map<String, Object> properties;

    public ApiException(ProblemType problemType, String detail) {
        this(problemType, detail, Map.of());
    }

    public ApiException(ProblemType problemType, String detail, Map<String, Object> properties) {
        super(detail);
        this.problemType = problemType;
        this.properties = Map.copyOf(properties);
    }

    /** 400 {@code validation-error} with the same {@code errors[{field, message}]} shape as Bean Validation. */
    public static ApiException validation(List<Map<String, String>> errors) {
        return new ApiException(ProblemType.VALIDATION_ERROR, "One or more fields are invalid.",
                Map.of("errors", List.copyOf(errors)));
    }

    public static ApiException weakPassword(List<String> violations) {
        return new ApiException(ProblemType.WEAK_PASSWORD, "Choose a stronger password.",
                Map.of("violations", List.copyOf(violations)));
    }

    public ProblemType problemType() {
        return problemType;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
