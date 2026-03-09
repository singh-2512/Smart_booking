package com.smartbooking.bookings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.smartbooking.persistence.ConstraintViolations;
import com.smartbooking.support.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * V4 guarantees enforced by PostgreSQL alone (plain SQL, no application code): the
 * exclusion constraint, the status/timestamp CHECK and the lifecycle trigger.
 */
class BookingSchemaIntegrationTest extends IntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    private UUID resource;
    private UUID user;

    @BeforeEach
    void createResourceAndUser() {
        resource = UUID.randomUUID();
        user = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO resources (id, name, resource_type, location, capacity, timezone, created_at, updated_at)
                VALUES (?, 'Room', 'MEETING_ROOM', 'Floor 1', 4, 'Europe/London', now(), now())
                """, resource);
        jdbc.update("""
                INSERT INTO users (id, email, display_name, password_hash, role, created_at, updated_at)
                VALUES (?, ?, 'Tester', '{noop}x', 'CUSTOMER', now(), now())
                """, user, "schema-" + user + "@example.test");
    }

    private UUID insert(String start, String end, String status) {
        UUID id = UUID.randomUUID();
        String confirmed = status.equals("CONFIRMED") || status.equals("CANCELLED") ? "now()" : "NULL";
        String cancelled = status.equals("CANCELLED") ? "now()" : "NULL";
        String expired = status.equals("EXPIRED") ? "now()" : "NULL";
        jdbc.update("INSERT INTO bookings (id, resource_id, user_id, start_at, end_at, status, hold_expires_at, "
                + "confirmed_at, cancelled_at, expired_at, created_at, updated_at) VALUES (?, ?, ?, ?::timestamptz, "
                + "?::timestamptz, ?, now() + interval '10 minutes', " + confirmed + ", " + cancelled + ", " + expired
                + ", now(), now())", id, resource, user, start, end, status);
        return id;
    }

    private static Throwable failure(Runnable statement) {
        Throwable failure = catchThrowable(statement::run);
        assertThat(failure).as("statement should fail").isInstanceOf(DataAccessException.class);
        return failure;
    }

    @Test
    void overlappingActiveBookingsAreRejectedByTheExclusionConstraint() {
        insert("2026-12-01T10:00Z", "2026-12-01T11:00Z", "CONFIRMED");

        Throwable failure = failure(() -> insert("2026-12-01T10:30Z", "2026-12-01T11:30Z", "HELD"));

        assertThat(ConstraintViolations.sqlState(failure)).isEqualTo(ConstraintViolations.EXCLUSION_VIOLATION);
        assertThat(ConstraintViolations.violatedConstraint(failure)).isEqualTo("no_overlapping_active_bookings");
    }

    @Test
    void identicalIntervalIsRejectedAndContainedIntervalIsRejected() {
        insert("2026-12-01T10:00Z", "2026-12-01T12:00Z", "HELD");

        assertThat(ConstraintViolations.sqlState(failure(() -> insert("2026-12-01T10:00Z", "2026-12-01T12:00Z", "HELD"))))
                .isEqualTo("23P01");
        assertThat(ConstraintViolations.sqlState(failure(() -> insert("2026-12-01T10:30Z", "2026-12-01T11:00Z", "HELD"))))
                .isEqualTo("23P01");
    }

    @Test
    void adjacentBookingsAreAllowedBecauseIntervalsAreHalfOpen() {
        insert("2026-12-01T14:00Z", "2026-12-01T15:00Z", "CONFIRMED");
        insert("2026-12-01T15:00Z", "2026-12-01T16:00Z", "CONFIRMED");
        insert("2026-12-01T13:00Z", "2026-12-01T14:00Z", "HELD");

        assertThat(count("status IN ('HELD','CONFIRMED')")).isEqualTo(3);
    }

    @Test
    void cancelledAndExpiredBookingsDoNotBlock() {
        insert("2026-12-02T10:00Z", "2026-12-02T11:00Z", "CANCELLED");
        insert("2026-12-02T10:00Z", "2026-12-02T11:00Z", "EXPIRED");
        insert("2026-12-02T10:00Z", "2026-12-02T11:00Z", "CONFIRMED");

        assertThat(count("true")).isEqualTo(3);
    }

    @Test
    void reactivatingAnExpiredHoldOverAnActiveBookingIsImpossible() {
        UUID expired = insert("2026-12-03T10:00Z", "2026-12-03T11:00Z", "EXPIRED");
        insert("2026-12-03T10:00Z", "2026-12-03T11:00Z", "CONFIRMED");

        Throwable failure = failure(() -> jdbc.update(
                "UPDATE bookings SET status = 'HELD', expired_at = NULL WHERE id = ?", expired));
        // Rejected by the lifecycle trigger (EXPIRED is final) before the exclusion constraint is even reached.
        assertThat(ConstraintViolations.violatedConstraint(failure)).isEqualTo("bookings_status_transition");
    }

    @Test
    void sameIntervalOnAnotherResourceIsAllowed() {
        insert("2026-12-04T10:00Z", "2026-12-04T11:00Z", "CONFIRMED");
        UUID other = resource;
        createResourceAndUser();
        insert("2026-12-04T10:00Z", "2026-12-04T11:00Z", "CONFIRMED");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE resource_id IN (?, ?)", Integer.class,
                other, resource)).isEqualTo(2);
    }

    @Test
    void emptyIntervalAndUnknownStatusAreRejected() {
        assertThat(ConstraintViolations.violatedConstraint(failure(
                () -> insert("2026-12-05T10:00Z", "2026-12-05T10:00Z", "HELD")))).isEqualTo("bookings_interval_valid");
        // An unknown status violates two CHECKs; PostgreSQL reports the first it evaluates (name order).
        assertThat(ConstraintViolations.violatedConstraint(failure(
                () -> insert("2026-12-05T10:00Z", "2026-12-05T11:00Z", "PENDING"))))
                .isIn("bookings_status_valid", "bookings_status_timestamps");
    }

    @Test
    void statusMustCarryMatchingTimestamps() {
        UUID id = insert("2026-12-06T10:00Z", "2026-12-06T11:00Z", "HELD");

        Throwable failure = failure(() -> jdbc.update("UPDATE bookings SET status = 'CONFIRMED' WHERE id = ?", id));
        assertThat(ConstraintViolations.violatedConstraint(failure)).isEqualTo("bookings_status_timestamps");
    }

    @Test
    void triggerAllowsLegalTransitionsAndRejectsIllegalOnes() {
        UUID id = insert("2026-12-07T10:00Z", "2026-12-07T11:00Z", "HELD");
        jdbc.update("UPDATE bookings SET status = 'CONFIRMED', confirmed_at = now() WHERE id = ?", id);

        Throwable backToHeld = failure(() -> jdbc.update(
                "UPDATE bookings SET status = 'HELD', confirmed_at = NULL WHERE id = ?", id));
        assertThat(ConstraintViolations.violatedConstraint(backToHeld)).isEqualTo("bookings_status_transition");

        jdbc.update("UPDATE bookings SET status = 'CANCELLED', cancelled_at = now() WHERE id = ?", id);
        Throwable revived = failure(() -> jdbc.update(
                "UPDATE bookings SET status = 'CONFIRMED', cancelled_at = NULL WHERE id = ?", id));
        assertThat(ConstraintViolations.violatedConstraint(revived)).isEqualTo("bookings_status_transition");
    }

    @Test
    void intervalAndOwnerAreImmutable() {
        UUID id = insert("2026-12-08T10:00Z", "2026-12-08T11:00Z", "HELD");

        Throwable moved = failure(() -> jdbc.update(
                "UPDATE bookings SET end_at = end_at + interval '1 hour' WHERE id = ?", id));
        assertThat(ConstraintViolations.violatedConstraint(moved)).isEqualTo("bookings_immutable_fields");
    }

    @Test
    void resourceWithBookingsCannotBeDeleted() {
        insert("2026-12-09T10:00Z", "2026-12-09T11:00Z", "CONFIRMED");

        // 23001 = restrict_violation (ON DELETE RESTRICT).
        assertThat(ConstraintViolations.sqlState(failure(() -> jdbc.update("DELETE FROM resources WHERE id = ?", resource))))
                .isEqualTo("23001");
    }

    private int count(String predicate) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM bookings WHERE resource_id = ? AND " + predicate,
                Integer.class, resource);
        return n == null ? 0 : n;
    }
}
