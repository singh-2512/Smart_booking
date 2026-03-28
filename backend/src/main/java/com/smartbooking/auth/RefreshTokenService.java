package com.smartbooking.auth;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.config.ApiProcess;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh-token sessions (AUTH-03, AUTH-04, AUTH-09, AUTH-12).
 *
 * <p>A <em>family</em> is one sign-in session. {@link #rotate} exchanges a valid token for a
 * new one in the same family and marks the old one rotated. If a rotated token is presented
 * again after {@code reuse-grace}, someone holds a copy: the whole family is revoked and the
 * event audited ({@code REFRESH_TOKEN_REUSE_DETECTED}). Within the grace period it is treated
 * as a benign race (two tabs refreshing together) and only that request fails.
 */
@ApiProcess
@Service
public class RefreshTokenService {

    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final AuthProperties properties;
    private final Clock clock;

    public RefreshTokenService(JdbcTemplate jdbc, AuditLog audit, AuthProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
    }

    /** A newly issued raw token (only ever returned to the client in the cookie) and its session. */
    public record Issued(String rawToken, UUID familyId, UUID userId, Instant expiresAt) {
    }

    public record Session(UUID familyId, Instant startedAt, Instant lastUsedAt, Instant expiresAt, String userAgent) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Issued startSession(UUID userId, String userAgent) {
        return issue(userId, UUID.randomUUID(), userAgent);
    }

    /** Empty when the token is unknown, expired, revoked or reused. */
    @Transactional
    public Optional<Issued> rotate(String rawToken, String userAgent) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        List<TokenRow> rows = jdbc.query("""
                SELECT id, user_id, family_id, expires_at, rotated_at, revoked_at FROM refresh_tokens
                WHERE token_hash = ? FOR UPDATE
                """, (rs, n) -> new TokenRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getTimestamp(4).toInstant(), instant(rs.getTimestamp(5)),
                instant(rs.getTimestamp(6))), SecureTokens.hash(rawToken));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        TokenRow token = rows.getFirst();
        if (token.revokedAt() != null || !token.expiresAt().isAfter(now)) {
            return Optional.empty();
        }
        if (token.rotatedAt() != null) {
            if (token.rotatedAt().plus(properties.refresh().reuseGrace()).isBefore(now)) {
                revokeFamily(token.familyId(), "REUSE_DETECTED");
                audit.record(token.userId(), AuditAction.REFRESH_TOKEN_REUSE_DETECTED, "session", token.familyId(),
                        Map.of());
            }
            return Optional.empty();
        }
        jdbc.update("UPDATE refresh_tokens SET rotated_at = ? WHERE id = ?", Timestamp.from(now), token.id());
        return Optional.of(issue(token.userId(), token.familyId(), userAgent));
    }

    /** Logout: revokes the session the token belongs to, whatever the token's state. */
    @Transactional
    public Optional<UUID> revokeSessionOf(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        List<UUID> family = jdbc.queryForList("SELECT family_id FROM refresh_tokens WHERE token_hash = ?", UUID.class,
                SecureTokens.hash(rawToken));
        family.stream().findFirst().ifPresent(id -> revokeFamily(id, "LOGOUT"));
        return family.stream().findFirst();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean revokeFamilyOfUser(UUID userId, UUID familyId, String reason) {
        return jdbc.update("""
                UPDATE refresh_tokens SET revoked_at = ?, revoke_reason = ?
                WHERE family_id = ? AND user_id = ? AND revoked_at IS NULL
                """, Timestamp.from(clock.instant()), reason, familyId, userId) > 0;
    }

    /** Revokes every session of the user except {@code keepFamilyId} (may be null). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int revokeAllSessions(UUID userId, UUID keepFamilyId, String reason) {
        return jdbc.update("""
                UPDATE refresh_tokens SET revoked_at = ?, revoke_reason = ?
                WHERE user_id = ? AND revoked_at IS NULL AND (?::uuid IS NULL OR family_id <> ?::uuid)
                """, Timestamp.from(clock.instant()), reason, userId, keepFamilyId, keepFamilyId);
    }

    /** Active sessions: families whose newest token is neither rotated, revoked nor expired. */
    @Transactional(readOnly = true)
    public List<Session> activeSessions(UUID userId) {
        return jdbc.query("""
                SELECT t.family_id,
                       (SELECT min(issued_at) FROM refresh_tokens f WHERE f.family_id = t.family_id) AS started_at,
                       t.issued_at, t.expires_at, t.user_agent
                FROM refresh_tokens t
                WHERE t.user_id = ? AND t.revoked_at IS NULL AND t.rotated_at IS NULL AND t.expires_at > ?
                ORDER BY t.issued_at DESC
                """, (rs, n) -> new Session(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(),
                rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(), rs.getString(5)),
                userId, Timestamp.from(clock.instant()));
    }

    private void revokeFamily(UUID familyId, String reason) {
        jdbc.update("UPDATE refresh_tokens SET revoked_at = ?, revoke_reason = ? WHERE family_id = ? AND revoked_at IS NULL",
                Timestamp.from(clock.instant()), reason, familyId);
    }

    private Issued issue(UUID userId, UUID familyId, String userAgent) {
        String raw = SecureTokens.newToken();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.refresh().ttl());
        String agent = userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length()));
        jdbc.update("""
                INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, issued_at, expires_at, user_agent)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), userId, familyId, SecureTokens.hash(raw), Timestamp.from(now),
                Timestamp.from(expiresAt), agent);
        return new Issued(raw, familyId, userId, expiresAt);
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private record TokenRow(UUID id, UUID userId, UUID familyId, Instant expiresAt, Instant rotatedAt,
            Instant revokedAt) {
    }
}
