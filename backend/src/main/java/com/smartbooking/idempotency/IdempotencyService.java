package com.smartbooking.idempotency;

import com.smartbooking.persistence.ConstraintViolations;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs a mutation at most once per {@code (user, operation, Idempotency-Key)} and replays its
 * successful response for retries (IDEM-01…09).
 *
 * <p>Protocol, all inside <b>one</b> database transaction together with the operation:
 * <ol>
 *   <li>Look for a committed record. Same request hash → replay it; different hash → 409
 *       {@code idempotency-key-reused}; expired → delete it and continue.</li>
 *   <li>Insert a new record. If a concurrent request with the same key is still running,
 *       this insert blocks on the unique index ({@code idempotency_scope_unique}) until that
 *       transaction ends; after {@code lock-timeout} the caller gets 409
 *       {@code idempotency-request-in-progress}.</li>
 *   <li>Run the operation and store its response in the record; commit.</li>
 * </ol>
 * If the operation fails, the record rolls back with it, so a retry executes again — only
 * successful outcomes are replayed, and no record is ever left half-written. If the
 * concurrent request committed first, the blocked insert fails with a unique violation; that
 * is handled after the rolled-back transaction by reading the winner's record.
 *
 * <p>Idempotency is not conflict prevention: two different keys for the same slot are two
 * different requests, and the exclusion constraint decides between them.
 */
@Service
@EnableConfigurationProperties(IdempotencyProperties.class)
public class IdempotencyService {

    public static final String HEADER = "Idempotency-Key";
    static final String UNIQUE_CONSTRAINT = "idempotency_scope_unique";
    private static final String LOCK_NOT_AVAILABLE = "55P03";
    private static final Pattern VALID_KEY = Pattern.compile("[\\x21-\\x7E]{1,255}");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private final Clock clock;
    private final IdempotencyProperties properties;

    public IdempotencyService(JdbcTemplate jdbc, TransactionTemplate transactions, JsonMapper json, Clock clock,
            IdempotencyProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.json = json;
        this.clock = clock;
        this.properties = properties;
    }

    /** The HTTP outcome of an operation: status and response body. */
    public record Outcome(int status, Object body) {
    }

    /** What the caller sends back; {@code replayed} marks a stored response. */
    public record Result(int status, JsonNode body, boolean replayed) {
    }

    /**
     * @param request the parsed request plus any path parameters; its JSON form is fingerprinted
     * @param operation runs inside the transaction; throw to roll everything back
     */
    public Result execute(UUID userId, String operationName, String key, Object request, Supplier<Outcome> operation) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw new ApiException(ProblemType.IDEMPOTENCY_KEY_INVALID,
                    "Send an Idempotency-Key header of 1 to 255 visible ASCII characters (a UUID is recommended).");
        }
        String hash = fingerprint(operationName, request);
        // Two attempts: the second only runs after a concurrent request with the same key won the insert race.
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return transactions.execute(status -> runOnce(userId, operationName, key, hash, operation));
            } catch (DataIntegrityViolationException e) {
                if (!ConstraintViolations.violates(e, UNIQUE_CONSTRAINT)) {
                    throw e;
                }
            } catch (PessimisticLockingFailureException e) {
                // Only our bounded wait for a same-key request (lock_timeout, 55P03) means "in progress";
                // anything else (e.g. a deadlock inside the operation) is the operation's own failure.
                if (LOCK_NOT_AVAILABLE.equals(ConstraintViolations.sqlState(e))) {
                    throw inProgress();
                }
                throw e;
            }
        }
        throw inProgress();
    }

    private Result runOnce(UUID userId, String operationName, String key, String hash, Supplier<Outcome> operation) {
        Instant now = clock.instant();
        List<StoredRecord> existing = jdbc.query("""
                SELECT id, request_hash, response_status, response_body::text, expires_at
                FROM idempotency_records WHERE user_id = ? AND operation = ? AND idempotency_key = ?
                """, (rs, n) -> new StoredRecord(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getTimestamp(5).toInstant()), userId, operationName, key);
        if (!existing.isEmpty()) {
            StoredRecord record = existing.getFirst();
            if (record.expiresAt().isAfter(now)) {
                if (!record.requestHash().equals(hash)) {
                    throw new ApiException(ProblemType.IDEMPOTENCY_KEY_REUSED,
                            "This Idempotency-Key was already used for a different request. Use a new key.");
                }
                return new Result(record.status(), json.readTree(record.body()), true);
            }
            jdbc.update("DELETE FROM idempotency_records WHERE id = ?", record.id());
        }

        UUID id = UUID.randomUUID();
        // Bound the wait for a concurrent same-key request, then restore the default for the operation itself.
        jdbc.execute("SET LOCAL lock_timeout = '" + properties.lockTimeout().toMillis() + "ms'");
        jdbc.update("""
                INSERT INTO idempotency_records (id, user_id, operation, idempotency_key, request_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, userId, operationName, key, hash, Timestamp.from(now),
                Timestamp.from(now.plus(properties.retention())));
        jdbc.execute("SET LOCAL lock_timeout TO DEFAULT");

        Outcome outcome = operation.get();
        JsonNode body = json.valueToTree(outcome.body());
        jdbc.update("UPDATE idempotency_records SET response_status = ?, response_body = ?::jsonb WHERE id = ?",
                outcome.status(), json.writeValueAsString(body), id);
        return new Result(outcome.status(), body, false);
    }

    /** Retention clean-up (IDEM-07); run periodically by the worker. Returns rows deleted. */
    public int deleteExpired(int limit) {
        return jdbc.update("""
                DELETE FROM idempotency_records WHERE id IN (
                    SELECT id FROM idempotency_records WHERE expires_at <= ? ORDER BY expires_at LIMIT ?)
                """, Timestamp.from(clock.instant()), limit);
    }

    String fingerprint(String operationName, Object request) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            sha256.update(operationName.getBytes(StandardCharsets.UTF_8));
            sha256.update((byte) '\n');
            sha256.update(json.writeValueAsBytes(request));
            return HexFormat.of().formatHex(sha256.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static ApiException inProgress() {
        return new ApiException(ProblemType.IDEMPOTENCY_REQUEST_IN_PROGRESS,
                "A request with this Idempotency-Key is still being processed. Retry shortly.");
    }

    private record StoredRecord(UUID id, String requestHash, int status, String body, Instant expiresAt) {
    }
}
