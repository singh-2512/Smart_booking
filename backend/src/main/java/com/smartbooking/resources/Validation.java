package com.smartbooking.resources;

import com.smartbooking.web.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Collects field errors so a request is rejected once with every problem listed, in the
 * same {@code errors[{field, message}]} shape that Bean Validation produces.
 */
final class Validation {

    private final List<Map<String, String>> errors = new ArrayList<>();

    Validation check(boolean valid, String field, String message) {
        if (!valid) {
            errors.add(Map.of("field", field, "message", message));
        }
        return this;
    }

    void throwIfInvalid() {
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }
}
