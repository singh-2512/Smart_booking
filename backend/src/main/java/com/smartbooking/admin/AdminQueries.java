package com.smartbooking.admin;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read-only projections for administrator oversight (UI-10, AUDIT): bookings across all users
 * and the audit log. Every filter is a bind parameter; the sort order is fixed.
 */
@ApiProcess
@Component
public class AdminQueries {

    public static final PageQuery.SortSpec NO_SORT = new PageQuery.SortSpec(Map.of(), Sort.unsorted(), "id");

    public record BookingRow(UUID id, UUID resourceId, String resourceName, String resourceTimezone, UUID userId,
            String userEmail, String userName, Instant startAt, Instant endAt, String status, Instant createdAt) {
    }

    public record AuditRow(UUID id, Instant occurredAt, UUID actorId, String actorEmail, String action,
            String entityType, UUID entityId, String correlationId, JsonNode metadata) {
    }

    public record BookingFilter(UUID resourceId, UUID userId, String status, Instant from, Instant to) {
    }

    public record AuditFilter(String entityType, UUID entityId, UUID actorId, String action, Instant from,
            Instant to) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public AdminQueries(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public PageResponse<BookingRow> bookings(BookingFilter filter, PageQuery page) {
        StringBuilder where = new StringBuilder(" WHERE true");
        MapSqlParameterSource p = new MapSqlParameterSource();
        add(where, p, filter.resourceId(), " AND b.resource_id = :resourceId", "resourceId");
        add(where, p, filter.userId(), " AND b.user_id = :userId", "userId");
        add(where, p, filter.status(), " AND b.status = :status", "status");
        add(where, p, ts(filter.from()), " AND b.end_at > :from", "from");
        add(where, p, ts(filter.to()), " AND b.start_at < :to", "to");
        String from = " FROM bookings b JOIN resources r ON r.id = b.resource_id JOIN users u ON u.id = b.user_id";
        Long total = jdbc.queryForObject("SELECT count(*)" + from + where, p, Long.class);
        List<BookingRow> rows = jdbc.query("SELECT b.id, b.resource_id, r.name, r.timezone, b.user_id, u.email, "
                + "u.display_name, b.start_at, b.end_at, b.status, b.created_at" + from + where
                + " ORDER BY b.start_at DESC, b.id LIMIT :limit OFFSET :offset", page(p, page), this::bookingRow);
        return response(rows, page, total);
    }

    @Transactional(readOnly = true)
    public PageResponse<AuditRow> audit(AuditFilter filter, PageQuery page) {
        StringBuilder where = new StringBuilder(" WHERE true");
        MapSqlParameterSource p = new MapSqlParameterSource();
        add(where, p, filter.entityType(), " AND a.entity_type = :entityType", "entityType");
        add(where, p, filter.entityId(), " AND a.entity_id = :entityId", "entityId");
        add(where, p, filter.actorId(), " AND a.actor_id = :actorId", "actorId");
        add(where, p, filter.action(), " AND a.action = :action", "action");
        add(where, p, ts(filter.from()), " AND a.occurred_at >= :from", "from");
        add(where, p, ts(filter.to()), " AND a.occurred_at < :to", "to");
        String from = " FROM audit_events a LEFT JOIN users u ON u.id = a.actor_id";
        Long total = jdbc.queryForObject("SELECT count(*)" + from + where, p, Long.class);
        List<AuditRow> rows = jdbc.query("SELECT a.id, a.occurred_at, a.actor_id, u.email, a.action, a.entity_type, "
                + "a.entity_id, a.correlation_id, a.metadata::text" + from + where
                + " ORDER BY a.occurred_at DESC, a.id LIMIT :limit OFFSET :offset", page(p, page), this::auditRow);
        return response(rows, page, total);
    }

    private static void add(StringBuilder where, MapSqlParameterSource params, Object value, String clause,
            String name) {
        if (value != null && !(value instanceof String s && s.isBlank())) {
            where.append(clause);
            params.addValue(name, value);
        }
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static MapSqlParameterSource page(MapSqlParameterSource params, PageQuery page) {
        return params.addValue("limit", page.size()).addValue("offset", (long) page.page() * page.size());
    }

    private static <T> PageResponse<T> response(List<T> rows, PageQuery page, Long total) {
        long totalItems = total == null ? 0 : total;
        return new PageResponse<>(rows, page.page(), page.size(), totalItems,
                (int) ((totalItems + page.size() - 1) / page.size()));
    }

    private BookingRow bookingRow(ResultSet rs, int n) throws SQLException {
        return new BookingRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7),
                rs.getTimestamp(8).toInstant(), rs.getTimestamp(9).toInstant(), rs.getString(10),
                rs.getTimestamp(11).toInstant());
    }

    private AuditRow auditRow(ResultSet rs, int n) throws SQLException {
        return new AuditRow(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class), rs.getString(8),
                json.readTree(rs.getString(9)));
    }
}
