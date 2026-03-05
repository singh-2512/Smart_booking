package com.smartbooking.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Validated pagination and sorting parameters for list endpoints (API-03).
 *
 * <p>Convention: {@code ?page=0&size=20&sort=name,asc}. {@code page} is zero-based,
 * {@code size} is 1–{@value #MAX_SIZE}, and {@code sort} names one field from the
 * endpoint's allow-list (never a raw column, so clients cannot sort by unindexed or
 * sensitive fields). The entity id is always appended as a tie-breaker so that rows with
 * equal sort keys keep a stable order across pages.
 */
public record PageQuery(int page, int size, Sort sort) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    /**
     * Sorting rules of one endpoint.
     *
     * @param fields API sort name → entity property
     * @param defaultSort used when the client does not ask for a sort
     * @param tieBreaker unique property appended last (normally {@code "id"})
     */
    public record SortSpec(Map<String, String> fields, Sort defaultSort, String tieBreaker) {
    }

    public static PageQuery of(Integer page, Integer size, String sort, SortSpec spec) {
        List<Map<String, String>> errors = new ArrayList<>();
        int pageValue = page == null ? 0 : page;
        int sizeValue = size == null ? DEFAULT_SIZE : size;
        if (pageValue < 0) {
            errors.add(error("page", "must be 0 or greater"));
        }
        if (sizeValue < 1 || sizeValue > MAX_SIZE) {
            errors.add(error("size", "must be between 1 and " + MAX_SIZE));
        }
        Sort sortValue = spec.defaultSort();
        if (sort != null && !sort.isBlank()) {
            String[] parts = sort.split(",", -1);
            String property = spec.fields().get(parts[0].strip());
            String direction = parts.length > 1 ? parts[1].strip().toLowerCase(Locale.ROOT) : "asc";
            if (property == null) {
                errors.add(error("sort", "must be one of " + spec.fields().keySet().stream().sorted().toList()));
            } else if (parts.length > 2 || !(direction.equals("asc") || direction.equals("desc"))) {
                errors.add(error("sort", "direction must be asc or desc"));
            } else {
                sortValue = Sort.by(Sort.Direction.fromString(direction), property);
            }
        }
        if (!errors.isEmpty()) {
            throw new ApiException(ProblemType.VALIDATION_ERROR, "One or more query parameters are invalid.",
                    Map.of("errors", errors));
        }
        return new PageQuery(pageValue, sizeValue, sortValue.and(Sort.by(spec.tieBreaker())));
    }

    public Pageable toPageable() {
        return PageRequest.of(page, size, sort);
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }
}
