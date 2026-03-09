package com.smartbooking.resources;

import static com.smartbooking.resources.BookingWindowReason.BEYOND_HORIZON;
import static com.smartbooking.resources.BookingWindowReason.BLACKOUT;
import static com.smartbooking.resources.BookingWindowReason.INVALID_INTERVAL;
import static com.smartbooking.resources.BookingWindowReason.IN_PAST;
import static com.smartbooking.resources.BookingWindowReason.OFF_GRID;
import static com.smartbooking.resources.BookingWindowReason.OUTSIDE_OPERATING_HOURS;
import static com.smartbooking.resources.BookingWindowReason.RESOURCE_INACTIVE;
import static com.smartbooking.resources.BookingWindowReason.TOO_LONG;
import static com.smartbooking.resources.BookingWindowReason.TOO_SHORT;

import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Decides whether {@code [start, end)} can be booked on a resource (RES-14, BOOK-05,
 * BOOK-06, D-10). It checks the request against the resource's rules; it does <b>not</b>
 * check other bookings — conflicts are decided by the database exclusion constraint at
 * insert time (CONC-01), because any earlier check could be invalidated by a concurrent
 * transaction.
 *
 * <p>Time model: lengths are real elapsed time on the instant timeline; grid alignment
 * and opening hours are judged in the resource's local wall-clock time, via
 * {@link OperatingSchedule}.
 */
@Component
public class BookingWindowValidator {

    private final BlackoutRepository blackouts;
    private final Clock clock;

    public BookingWindowValidator(BlackoutRepository blackouts, Clock clock) {
        this.blackouts = blackouts;
        this.clock = clock;
    }

    /**
     * Throws 422 {@code booking-window-invalid} listing every reason if the interval cannot
     * be booked. Callers run this inside the booking transaction, before the insert.
     */
    public void requireBookable(Resource resource, Instant start, Instant end) {
        List<Blackout> overlapping = start != null && end != null && start.isBefore(end)
                ? blackouts.findOverlapping(resource.getId(), start, end)
                : List.of();
        List<BookingWindowReason> reasons = violations(resource, start, end, overlapping, clock.instant());
        if (!reasons.isEmpty()) {
            throw new ApiException(ProblemType.BOOKING_WINDOW_INVALID,
                    "The requested time cannot be booked for this resource.",
                    Map.of("reasons", reasons.stream().map(Enum::name).toList()));
        }
    }

    /** Every violated rule, in a stable order; empty if the interval is bookable. */
    public static List<BookingWindowReason> violations(Resource resource, Instant start, Instant end,
            List<Blackout> overlappingBlackouts, Instant now) {
        if (start == null || end == null || !start.isBefore(end)) {
            return List.of(INVALID_INTERVAL);
        }
        List<BookingWindowReason> reasons = new ArrayList<>();
        BookingPolicy policy = resource.getPolicy();

        if (!resource.isActive()) {
            reasons.add(RESOURCE_INACTIVE);
        }
        if (start.isBefore(now)) {
            reasons.add(IN_PAST);
        }
        if (start.isAfter(now.plus(Duration.ofDays(policy.bookingHorizonDays())))) {
            reasons.add(BEYOND_HORIZON);
        }
        if (!onGrid(start, resource, policy.slotMinutes()) || !onGrid(end, resource, policy.slotMinutes())) {
            reasons.add(OFF_GRID);
        }
        long minutes = Duration.between(start, end).toMinutes();
        if (minutes < policy.minBookingMinutes()) {
            reasons.add(TOO_SHORT);
        }
        if (minutes > policy.maxBookingMinutes()) {
            reasons.add(TOO_LONG);
        }
        LocalDate localDate = start.atZone(resource.getZone()).toLocalDate();
        boolean insideOneWindow = OperatingSchedule.windowsOn(resource, localDate).stream()
                .anyMatch(window -> window.contains(start, end));
        if (!insideOneWindow) {
            reasons.add(OUTSIDE_OPERATING_HOURS);
        }
        if (!overlappingBlackouts.isEmpty()) {
            reasons.add(BLACKOUT);
        }
        return reasons;
    }

    /** Whole minutes whose local minute-of-day is a multiple of the slot size. */
    static boolean onGrid(Instant instant, Resource resource, int slotMinutes) {
        ZonedDateTime local = instant.atZone(resource.getZone());
        if (local.getSecond() != 0 || local.getNano() != 0) {
            return false;
        }
        int minuteOfDay = local.getHour() * 60 + local.getMinute();
        return minuteOfDay % slotMinutes == 0;
    }
}
