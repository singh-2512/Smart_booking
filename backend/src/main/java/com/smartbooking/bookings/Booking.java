package com.smartbooking.bookings;

import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

/**
 * A reservation of one resource for {@code [startAt, endAt)} (BOOK-01…07). Every booking
 * starts as a {@link BookingStatus#HELD} hold with an expiry; the methods below are the only
 * way to change its status and enforce the lifecycle in Java, mirroring the database trigger.
 *
 * <p>The entity never checks for overlaps: that is the exclusion constraint's job, at insert
 * time, where concurrent transactions cannot slip past it.
 */
@Entity
@Table(name = "bookings")
public class Booking {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "resource_id", nullable = false, updatable = false)
    private UUID resourceId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "start_at", nullable = false, updatable = false)
    private Instant startAt;

    @Column(name = "end_at", nullable = false, updatable = false)
    private Instant endAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private BookingStatus status;

    @Column(name = "hold_expires_at", nullable = false)
    private Instant holdExpiresAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancelled_by")
    private UUID cancelledBy;

    @Column(name = "expired_at")
    private Instant expiredAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Booking() {
        // for JPA
    }

    private Booking(UUID resourceId, UUID userId, Instant startAt, Instant endAt, Instant holdExpiresAt) {
        this.resourceId = Objects.requireNonNull(resourceId);
        this.userId = Objects.requireNonNull(userId);
        this.startAt = Objects.requireNonNull(startAt);
        this.endAt = Objects.requireNonNull(endAt);
        if (!startAt.isBefore(endAt)) {
            throw new IllegalArgumentException("start must be before end");
        }
        this.status = BookingStatus.HELD;
        this.holdExpiresAt = Objects.requireNonNull(holdExpiresAt);
    }

    /** A new hold that blocks the interval until {@code now + holdDuration}. */
    public static Booking hold(UUID resourceId, UUID userId, Instant startAt, Instant endAt, Instant now,
            Duration holdDuration) {
        return new Booking(resourceId, userId, startAt, endAt, now.plus(holdDuration));
    }

    /**
     * Confirms a hold (BOOK-03): only while the hold has not expired, even if the expiry
     * worker has not marked it {@code EXPIRED} yet.
     */
    public void confirm(Instant now) {
        if (status == BookingStatus.CONFIRMED) {
            return; // confirming twice is harmless; the response is the same
        }
        requireTransition(BookingStatus.CONFIRMED);
        if (!now.isBefore(holdExpiresAt)) {
            throw new ApiException(ProblemType.HOLD_EXPIRED, "This hold has expired; place a new hold.",
                    Map.of("holdExpiresAt", holdExpiresAt.toString()));
        }
        status = BookingStatus.CONFIRMED;
        confirmedAt = now;
    }

    /** Cancels a hold or confirmed booking; policy checks (cut-off) belong to the caller. */
    public void cancel(Instant now, UUID actorId) {
        if (status == BookingStatus.CANCELLED) {
            return;
        }
        requireTransition(BookingStatus.CANCELLED);
        status = BookingStatus.CANCELLED;
        cancelledAt = now;
        cancelledBy = actorId;
    }

    /** Marks an unconfirmed hold whose expiry has passed as {@code EXPIRED}. */
    public void expire(Instant now) {
        requireTransition(BookingStatus.EXPIRED);
        if (now.isBefore(holdExpiresAt)) {
            throw new IllegalStateException("hold " + id + " has not expired yet");
        }
        status = BookingStatus.EXPIRED;
        expiredAt = now;
    }

    public boolean isHoldExpired(Instant now) {
        return status == BookingStatus.HELD && !now.isBefore(holdExpiresAt);
    }

    private void requireTransition(BookingStatus next) {
        if (!status.canTransitionTo(next)) {
            throw new ApiException(ProblemType.BOOKING_STATE_CONFLICT,
                    "A " + status + " booking cannot become " + next + ".",
                    Map.of("status", status.name()));
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getResourceId() {
        return resourceId;
    }

    public UUID getUserId() {
        return userId;
    }

    public Instant getStartAt() {
        return startAt;
    }

    public Instant getEndAt() {
        return endAt;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public Instant getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    public UUID getCancelledBy() {
        return cancelledBy;
    }

    public Instant getExpiredAt() {
        return expiredAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
