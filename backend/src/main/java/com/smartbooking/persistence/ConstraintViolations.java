package com.smartbooking.persistence;

import java.sql.SQLException;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/**
 * Identifies which database constraint a failed statement violated. Business code maps
 * specific constraints to specific outcomes (a booking conflict is a 409, a duplicate email
 * is "already registered") and must never guess from exception messages.
 *
 * <p>The name is read from PostgreSQL's own error report ({@link ServerErrorMessage}), which
 * is present for every constraint type, including exclusion constraints (SQLSTATE 23P01)
 * and trigger errors raised with {@code USING CONSTRAINT = ...}.
 */
public final class ConstraintViolations {

    /** SQLSTATE of an exclusion-constraint violation. */
    public static final String EXCLUSION_VIOLATION = "23P01";

    private ConstraintViolations() {
    }

    /** True if {@code error} (or a cause) is a violation of the named constraint. */
    public static boolean violates(Throwable error, String constraintName) {
        return constraintName.equalsIgnoreCase(violatedConstraint(error));
    }

    /** The violated constraint's name, or {@code null} if the error is not a constraint violation. */
    public static String violatedConstraint(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException psql && psql.getServerErrorMessage() != null) {
                return psql.getServerErrorMessage().getConstraint();
            }
        }
        return null;
    }

    /** The SQLSTATE of the first SQL exception in the cause chain, or {@code null}. */
    public static String sqlState(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
