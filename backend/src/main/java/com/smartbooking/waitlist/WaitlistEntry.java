package com.smartbooking.waitlist;

import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

/** One user waiting for one exact interval of one resource (WAIT-01…12). Table: V8. */
@Entity
@Table(name = "waitlist_entries")
public class WaitlistEntry {

    public enum Status {
        WAITING, OFFERED, ACCEPTED, DECLINED, EXPIRED, CANCELLED;

        public boolean isActive() {
            return this == WAITING || this == OFFERED;
        }
    }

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
    private Status status;

    @Column(name = "offered_booking_id")
    private UUID offeredBookingId;

    @Column(name = "offer_expires_at")
    private Instant offerExpiresAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected WaitlistEntry() {
        // for JPA
    }

    public WaitlistEntry(UUID resourceId, UUID userId, Instant startAt, Instant endAt) {
        this.resourceId = Objects.requireNonNull(resourceId);
        this.userId = Objects.requireNonNull(userId);
        this.startAt = Objects.requireNonNull(startAt);
        this.endAt = Objects.requireNonNull(endAt);
        this.status = Status.WAITING;
    }

    void offer(UUID bookingId, Instant expiresAt) {
        require(Status.WAITING);
        status = Status.OFFERED;
        offeredBookingId = Objects.requireNonNull(bookingId);
        offerExpiresAt = Objects.requireNonNull(expiresAt);
    }

    void accept() {
        require(Status.OFFERED);
        status = Status.ACCEPTED;
    }

    void decline() {
        require(Status.OFFERED);
        status = Status.DECLINED;
    }

    void expire() {
        if (!status.isActive()) {
            throw new IllegalStateException("entry " + id + " is " + status);
        }
        status = Status.EXPIRED;
    }

    void cancel() {
        if (!status.isActive()) {
            throw new ApiException(ProblemType.WAITLIST_STATE_CONFLICT, "This waitlist entry is already " + status + ".",
                    Map.of("status", status.name()));
        }
        status = Status.CANCELLED;
    }

    private void require(Status expected) {
        if (status != expected) {
            throw new ApiException(ProblemType.WAITLIST_STATE_CONFLICT,
                    "This waitlist entry is " + status + ", not " + expected + ".", Map.of("status", status.name()));
        }
    }

    boolean overlaps(Instant from, Instant to) {
        return startAt.isBefore(to) && from.isBefore(endAt);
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

    public Status getStatus() {
        return status;
    }

    public UUID getOfferedBookingId() {
        return offeredBookingId;
    }

    public Instant getOfferExpiresAt() {
        return offerExpiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
