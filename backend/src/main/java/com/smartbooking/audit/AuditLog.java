package com.smartbooking.audit;

import com.smartbooking.observability.CorrelationIdFilter;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes durable audit events (AUDIT-01…08) in the caller's transaction: an audit row exists
 * if and only if the change it describes committed. {@code MANDATORY} makes calling it outside
 * a transaction a programming error instead of a silently separate commit.
 *
 * <p>Metadata must be non-sensitive. Keys that commonly carry credentials are rejected so a
 * mistake fails loudly in tests rather than leaking secrets into an append-only table.
 */
@Component
public class AuditLog {

    private static final Set<String> FORBIDDEN_KEYS = Set.of("password", "passwordhash", "token", "accesstoken",
            "refreshtoken", "secret", "authorization");

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final Clock clock;

    public AuditLog(JdbcTemplate jdbc, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID actorId, AuditAction action, String entityType, UUID entityId, Map<String, ?> metadata) {
        for (String key : metadata.keySet()) {
            if (FORBIDDEN_KEYS.contains(key.toLowerCase(java.util.Locale.ROOT).replace("_", ""))) {
                throw new IllegalArgumentException("Audit metadata must not contain '" + key + "'");
            }
        }
        jdbc.update("""
                INSERT INTO audit_events (id, occurred_at, actor_id, action, entity_type, entity_id, correlation_id, metadata)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """, UUID.randomUUID(), Timestamp.from(clock.instant()), actorId, action.name(), entityType, entityId,
                CorrelationIdFilter.current(), json.writeValueAsString(metadata));
    }
}
