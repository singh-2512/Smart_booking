package com.smartbooking.resources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smartbooking.support.IntegrationTest;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The V3 constraints enforced by PostgreSQL itself, written with plain SQL so they are
 * proven independently of the Java validation (which could be bypassed by a bug or a
 * hand-written script).
 */
class ResourceSchemaIntegrationTest extends IntegrationTest {

    private static final String INSERT_RESOURCE = """
            INSERT INTO resources (id, name, resource_type, location, capacity, timezone, created_at, updated_at)
            VALUES (?, 'Room', ?, 'Floor 1', ?, 'Europe/London', now(), now())
            """;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void columnDefaultsGiveAValidPolicy() {
        UUID id = insertResource("MEETING_ROOM", 4);

        Integer hold = jdbc.queryForObject("SELECT hold_minutes FROM resources WHERE id = ?", Integer.class, id);
        assertThat(hold).isEqualTo(10);
    }

    @Test
    void rejectsUnknownTypeAndOutOfRangeCapacity() {
        assertThat(sqlState(() -> insertResource("SPACESHIP", 4))).isEqualTo("23514");
        assertThat(sqlState(() -> insertResource("MEETING_ROOM", 0))).isEqualTo("23514");
    }

    @Test
    void rejectsInconsistentPolicy() {
        UUID id = insertResource("MEETING_ROOM", 4);

        assertThat(sqlState(() -> jdbc.update(
                "UPDATE resources SET min_booking_minutes = 300, max_booking_minutes = 240 WHERE id = ?", id)))
                .isEqualTo("23514");
        assertThat(sqlState(() -> jdbc.update("UPDATE resources SET slot_minutes = 7 WHERE id = ?", id)))
                .isEqualTo("23514");
    }

    @Test
    void operatingHoursMayTouchButNotOverlap() {
        UUID id = insertResource("MEETING_ROOM", 4);
        insertHours(id, 1, 540, 720);  // Mon 09:00-12:00
        insertHours(id, 1, 720, 1020); // Mon 12:00-17:00 touches: allowed by the half-open range
        insertHours(id, 2, 600, 1440); // Tue 10:00-24:00

        // 23P01 = exclusion_violation (operating_hours_no_overlap)
        assertThat(sqlState(() -> insertHours(id, 1, 690, 780))).isEqualTo("23P01");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM resource_operating_hours WHERE resource_id = ?", Integer.class, id)).isEqualTo(3);
    }

    @Test
    void sameIntervalOnDifferentDaysOrResourcesIsAllowed() {
        UUID first = insertResource("MEETING_ROOM", 4);
        UUID second = insertResource("MEETING_ROOM", 4);
        insertHours(first, 3, 540, 1020);
        insertHours(first, 4, 540, 1020);
        insertHours(second, 3, 540, 1020);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM resource_operating_hours WHERE resource_id IN (?, ?)",
                Integer.class, first, second)).isEqualTo(3);
    }

    @Test
    void rejectsInvertedOrOutOfDayHours() {
        UUID id = insertResource("MEETING_ROOM", 4);

        assertThat(sqlState(() -> insertHours(id, 1, 1020, 540))).isEqualTo("23514");
        assertThat(sqlState(() -> insertHours(id, 1, 540, 1500))).isEqualTo("23514");
        assertThat(sqlState(() -> insertHours(id, 8, 540, 1020))).isEqualTo("23514");
    }

    @Test
    void rejectsEmptyBlackoutAndCascadesHoursAndBlackoutsWithResource() {
        UUID id = insertResource("MEETING_ROOM", 4);
        insertHours(id, 1, 540, 1020);
        jdbc.update("""
                INSERT INTO resource_blackouts (id, resource_id, starts_at, ends_at, created_at)
                VALUES (?, ?, '2026-12-01 10:00Z', '2026-12-01 12:00Z', now())
                """, UUID.randomUUID(), id);

        assertThat(sqlState(() -> jdbc.update("""
                INSERT INTO resource_blackouts (id, resource_id, starts_at, ends_at, created_at)
                VALUES (?, ?, '2026-12-01 10:00Z', '2026-12-01 10:00Z', now())
                """, UUID.randomUUID(), id))).isEqualTo("23514");

        jdbc.update("DELETE FROM resources WHERE id = ?", id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM resource_blackouts WHERE resource_id = ?",
                Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM resource_operating_hours WHERE resource_id = ?",
                Integer.class, id)).isZero();
    }

    private UUID insertResource(String type, int capacity) {
        UUID id = UUID.randomUUID();
        jdbc.update(INSERT_RESOURCE, id, type, capacity);
        return id;
    }

    private void insertHours(UUID resourceId, int day, int opens, int closes) {
        jdbc.update("INSERT INTO resource_operating_hours (resource_id, day_of_week, opens_minute, closes_minute) "
                + "VALUES (?, ?, ?, ?)", resourceId, day, opens, closes);
    }

    /** Runs a statement expected to fail and returns PostgreSQL's SQLSTATE. */
    private static String sqlState(Runnable statement) {
        Throwable failure = org.assertj.core.api.Assertions.catchThrowable(statement::run);
        assertThat(failure).isInstanceOf(DataAccessException.class);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        throw new AssertionError("No SQLSTATE in " + failure);
    }

    @Test
    void sqlStateHelperFailsWhenStatementSucceeds() {
        assertThatThrownBy(() -> sqlState(() -> jdbc.queryForObject("SELECT 1", Integer.class)))
                .isInstanceOf(AssertionError.class);
    }
}
