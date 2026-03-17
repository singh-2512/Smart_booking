package com.smartbooking.auth;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single-use email tokens for verification (AUTH-06) and password reset (AUTH-07).
 *
 * <p>{@link #issue} is called by the notification worker at the moment it sends the email,
 * so the raw token exists only in that process and in the message — never in the outbox, the
 * queue or the logs (OUTBOX-08). {@link #consume} atomically marks a token used: a token works
 * once, before its expiry.
 */
@Service
public class EmailTokenService {

    public enum Purpose {
        EMAIL_VERIFICATION("email_verification_tokens"),
        PASSWORD_RESET("password_reset_tokens");

        private final String table;

        Purpose(String table) {
            this.table = table;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final AuthProperties properties;

    public EmailTokenService(JdbcTemplate jdbc, Clock clock, AuthProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.properties = properties;
    }

    /** Creates a token and returns its raw value, for embedding in the email link. */
    @Transactional
    public String issue(Purpose purpose, UUID userId) {
        String raw = SecureTokens.newToken();
        Instant now = clock.instant();
        Duration ttl = purpose == Purpose.EMAIL_VERIFICATION ? properties.verificationTokenTtl()
                : properties.resetTokenTtl();
        jdbc.update("INSERT INTO " + purpose.table + " (id, user_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), userId, SecureTokens.hash(raw), Timestamp.from(now),
                Timestamp.from(now.plus(ttl)));
        return raw;
    }

    /** Marks the token consumed and returns its user, if it exists, is unused and has not expired. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> consume(Purpose purpose, String rawToken) {
        if (rawToken == null || rawToken.isBlank() || rawToken.length() > 100) {
            return Optional.empty();
        }
        Timestamp now = Timestamp.from(clock.instant());
        // One statement: two concurrent uses cannot both succeed.
        List<UUID> users = jdbc.queryForList("UPDATE " + purpose.table + " SET consumed_at = ? "
                + "WHERE token_hash = ? AND consumed_at IS NULL AND expires_at > ? RETURNING user_id", UUID.class,
                now, SecureTokens.hash(rawToken), now);
        return users.stream().findFirst();
    }

    /** Invalidates every outstanding token of that purpose for the user (after a successful reset). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void consumeAll(Purpose purpose, UUID userId) {
        jdbc.update("UPDATE " + purpose.table + " SET consumed_at = ? WHERE user_id = ? AND consumed_at IS NULL",
                Timestamp.from(clock.instant()), userId);
    }
}
