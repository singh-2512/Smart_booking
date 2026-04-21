package com.smartbooking.audit;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * AUDIT-08: credentials never reach the append-only audit table. The key check runs before any
 * SQL, so no database (and no JdbcTemplate) is needed to prove it.
 */
class AuditLogTest {

    private final AuditLog audit = new AuditLog(null, null, Clock.systemUTC());

    @ParameterizedTest
    @ValueSource(strings = {"password", "Password", "password_hash", "token", "accessToken", "refresh_token",
            "REFRESHTOKEN", "secret", "Authorization"})
    void metadataKeysThatCarryCredentialsAreRejected(String key) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> audit.record(UUID.randomUUID(), AuditAction.values()[0], "user", UUID.randomUUID(),
                        Map.of("email", "a@example.test", key, "x")))
                .withMessageContaining(key);
    }
}
