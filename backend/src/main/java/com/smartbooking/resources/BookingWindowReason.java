package com.smartbooking.resources;

/**
 * Why a requested interval cannot be booked. The names are part of the API contract
 * ({@code reasons[]} in the {@code booking-window-invalid} problem): clients map them to
 * messages, so they must not be renamed.
 */
public enum BookingWindowReason {
    /** {@code start} is not before {@code end}. */
    INVALID_INTERVAL,
    /** The resource is disabled. */
    RESOURCE_INACTIVE,
    /** The interval starts before now. */
    IN_PAST,
    /** The interval starts later than the booking horizon allows. */
    BEYOND_HORIZON,
    /** Start or end is not on the resource's slot grid in local time (D-10). */
    OFF_GRID,
    /** Shorter than the policy minimum (real elapsed time). */
    TOO_SHORT,
    /** Longer than the policy maximum (real elapsed time). */
    TOO_LONG,
    /** Not entirely inside one opening window of the start's local date. */
    OUTSIDE_OPERATING_HOURS,
    /** Overlaps a blackout period. */
    BLACKOUT
}
