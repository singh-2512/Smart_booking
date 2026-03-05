package com.smartbooking.web;

import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

/**
 * JSON shape of every paginated response. A dedicated record rather than Spring Data's
 * {@code Page}, whose serialised form is an implementation detail and not a stable contract.
 */
public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages) {

    public static <E, T> PageResponse<T> from(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(page.getContent().stream().map(mapper).toList(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }
}
