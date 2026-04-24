package com.smartbooking.resources;

import com.smartbooking.resources.ResourceDtos.ResourceSummary;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Catalogue search. Filters compose into one parameterised SQL statement:
 * values are always bind parameters, and the ORDER BY column comes from a fixed allow-list,
 * never from client text. Amenity filters use array containment ({@code amenities @> ...}),
 * served by the GIN index; free-text search uses {@code ILIKE} on one concatenated expression,
 * served by the trigram index {@code resources_search_trgm_idx} (V9; chosen from measured EXPLAIN ANALYZE plans).
 */
@Component
public class ResourceSearch {

    public static final PageQuery.SortSpec SORT = new PageQuery.SortSpec(
            Map.of("name", "name", "capacity", "capacity", "location", "location"), Sort.by("name"), "id");

    private static final Map<String, String> COLUMNS = Map.of("name", "name", "capacity", "capacity",
            "location", "location", "id", "id");

    public record Criteria(String query, ResourceType type, Integer minCapacity, List<String> amenities,
            String location, boolean includeInactive) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final ResourceRepository resources;

    public ResourceSearch(NamedParameterJdbcTemplate jdbc, ResourceRepository resources) {
        this.jdbc = jdbc;
        this.resources = resources;
    }

    @Transactional(readOnly = true)
    public PageResponse<ResourceSummary> search(Criteria criteria, PageQuery page) {
        StringBuilder where = new StringBuilder(" WHERE true");
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (!criteria.includeInactive()) {
            where.append(" AND active");
        }
        if (criteria.query() != null && !criteria.query().isBlank()) {
            // Same expression as resources_search_trgm_idx (V9), so the trigram index applies.
            where.append(" AND (name || ' ' || location || ' ' || description) ILIKE :q");
            params.addValue("q", "%" + escapeLike(criteria.query().strip()) + "%");
        }
        if (criteria.type() != null) {
            where.append(" AND resource_type = :type");
            params.addValue("type", criteria.type().name());
        }
        if (criteria.minCapacity() != null) {
            where.append(" AND capacity >= :minCapacity");
            params.addValue("minCapacity", criteria.minCapacity());
        }
        if (criteria.amenities() != null && !criteria.amenities().isEmpty()) {
            where.append(" AND amenities @> CAST(:amenities AS text[])");
            params.addValue("amenities", criteria.amenities().stream()
                    .map(a -> a.strip().toLowerCase(Locale.ROOT)).toArray(String[]::new));
        }
        if (criteria.location() != null && !criteria.location().isBlank()) {
            where.append(" AND location ILIKE :location");
            params.addValue("location", "%" + escapeLike(criteria.location().strip()) + "%");
        }

        Long total = jdbc.queryForObject("SELECT count(*) FROM resources" + where, params, Long.class);
        params.addValue("limit", page.size()).addValue("offset", (long) page.page() * page.size());
        List<UUID> ids = jdbc.queryForList("SELECT id FROM resources" + where + orderBy(page.sort())
                + " LIMIT :limit OFFSET :offset", params, UUID.class);

        Map<UUID, Integer> position = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            position.put(ids.get(i), i);
        }
        List<ResourceSummary> items = new ArrayList<>(resources.findAllById(ids).stream()
                .sorted(Comparator.comparing(r -> position.get(r.getId())))
                .map(ResourceSummary::from)
                .toList());
        long totalItems = total == null ? 0 : total;
        int totalPages = (int) ((totalItems + page.size() - 1) / page.size());
        return new PageResponse<>(items, page.page(), page.size(), totalItems, totalPages);
    }

    private static String orderBy(Sort sort) {
        List<String> parts = new ArrayList<>();
        for (Sort.Order order : sort) {
            String column = COLUMNS.get(order.getProperty());
            if (column == null) {
                throw new IllegalArgumentException("Unsupported sort property " + order.getProperty());
            }
            parts.add(column + (order.isAscending() ? " ASC" : " DESC"));
        }
        return " ORDER BY " + String.join(", ", parts);
    }

    /** {@code %} and {@code _} typed by the user match literally. */
    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
