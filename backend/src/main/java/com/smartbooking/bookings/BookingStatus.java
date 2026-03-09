package com.smartbooking.bookings;

import java.util.Set;

/**
 * Reservation lifecycle (BOOK-01, BOOK-07). The same transitions are enforced by the
 * {@code bookings_guard_update} trigger in {@code V4__bookings.sql}.
 *
 * <pre>
 *   HELD ──confirm──▶ CONFIRMED ──cancel──▶ CANCELLED
 *    │  └──cancel──────────────────────────▶ CANCELLED
 *    └────expire──▶ EXPIRED
 * </pre>
 */
public enum BookingStatus {
    HELD,
    CONFIRMED,
    CANCELLED,
    EXPIRED;

    /** Statuses covered by the {@code no_overlapping_active_bookings} exclusion constraint. */
    public static final Set<BookingStatus> ACTIVE = Set.of(HELD, CONFIRMED);

    public boolean canTransitionTo(BookingStatus next) {
        return switch (this) {
            case HELD -> next == CONFIRMED || next == CANCELLED || next == EXPIRED;
            case CONFIRMED -> next == CANCELLED;
            case CANCELLED, EXPIRED -> false;
        };
    }

    public boolean isActive() {
        return ACTIVE.contains(this);
    }
}
