package com.smartbooking.resources;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.time.Duration;
import java.util.Set;

/**
 * Per-resource booking rules (RES-11), stored as columns of {@code resources}. Every limit
 * is also a CHECK constraint in {@code V3__resources.sql}; this class validates first so
 * clients get field-level messages instead of a constraint violation.
 *
 * <p>{@code slotMinutes} is the booking grid: starts, ends and lengths must be multiples of
 * it in the resource's local time. It also drives how the availability calendar is drawn.
 */
@Embeddable
public class BookingPolicy {

    public static final Set<Integer> ALLOWED_SLOTS = Set.of(5, 10, 15, 20, 30, 60);

    @Column(name = "hold_minutes", nullable = false)
    private int holdMinutes;

    @Column(name = "waitlist_offer_minutes", nullable = false)
    private int waitlistOfferMinutes;

    @Column(name = "slot_minutes", nullable = false)
    private int slotMinutes;

    @Column(name = "min_booking_minutes", nullable = false)
    private int minBookingMinutes;

    @Column(name = "max_booking_minutes", nullable = false)
    private int maxBookingMinutes;

    @Column(name = "booking_horizon_days", nullable = false)
    private int bookingHorizonDays;

    @Column(name = "cancellation_cutoff_minutes", nullable = false)
    private int cancellationCutoffMinutes;

    protected BookingPolicy() {
        // for JPA
    }

    public BookingPolicy(int holdMinutes, int waitlistOfferMinutes, int slotMinutes, int minBookingMinutes,
            int maxBookingMinutes, int bookingHorizonDays, int cancellationCutoffMinutes) {
        new Validation()
                .check(holdMinutes >= 1 && holdMinutes <= 60, "policy.holdMinutes", "must be between 1 and 60")
                .check(waitlistOfferMinutes >= 5 && waitlistOfferMinutes <= 1440, "policy.waitlistOfferMinutes",
                        "must be between 5 and 1440")
                .check(ALLOWED_SLOTS.contains(slotMinutes), "policy.slotMinutes", "must be one of 5, 10, 15, 20, 30, 60")
                .check(minBookingMinutes > 0 && minBookingMinutes <= maxBookingMinutes, "policy.minBookingMinutes",
                        "must be positive and not greater than maxBookingMinutes")
                .check(maxBookingMinutes <= 1440, "policy.maxBookingMinutes", "must be at most 1440")
                .check(slotMinutes > 0 && minBookingMinutes % slotMinutes == 0 && maxBookingMinutes % slotMinutes == 0,
                        "policy.slotMinutes", "booking lengths must be multiples of the slot size")
                .check(bookingHorizonDays >= 1 && bookingHorizonDays <= 365, "policy.bookingHorizonDays",
                        "must be between 1 and 365")
                .check(cancellationCutoffMinutes >= 0 && cancellationCutoffMinutes <= 10080,
                        "policy.cancellationCutoffMinutes", "must be between 0 and 10080")
                .throwIfInvalid();
        this.holdMinutes = holdMinutes;
        this.waitlistOfferMinutes = waitlistOfferMinutes;
        this.slotMinutes = slotMinutes;
        this.minBookingMinutes = minBookingMinutes;
        this.maxBookingMinutes = maxBookingMinutes;
        this.bookingHorizonDays = bookingHorizonDays;
        this.cancellationCutoffMinutes = cancellationCutoffMinutes;
    }

    /** Defaults matching the column defaults in V3. */
    public static BookingPolicy defaults() {
        return new BookingPolicy(10, 30, 15, 30, 240, 60, 0);
    }

    public Duration holdDuration() {
        return Duration.ofMinutes(holdMinutes);
    }

    public Duration waitlistOfferDuration() {
        return Duration.ofMinutes(waitlistOfferMinutes);
    }

    public int holdMinutes() {
        return holdMinutes;
    }

    public int waitlistOfferMinutes() {
        return waitlistOfferMinutes;
    }

    public int slotMinutes() {
        return slotMinutes;
    }

    public int minBookingMinutes() {
        return minBookingMinutes;
    }

    public int maxBookingMinutes() {
        return maxBookingMinutes;
    }

    public int bookingHorizonDays() {
        return bookingHorizonDays;
    }

    public int cancellationCutoffMinutes() {
        return cancellationCutoffMinutes;
    }
}
