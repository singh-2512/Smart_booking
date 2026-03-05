package com.smartbooking.resources;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UuidGenerator;

/**
 * A closure of one resource during {@code [startsAt, endsAt)} (RES-09). Stored as instants,
 * so a closure is unambiguous across daylight-saving changes. Kept as its own entity
 * (referencing the resource by id) because blackouts are managed and queried separately
 * and a resource may accumulate many of them.
 */
@Entity
@Table(name = "resource_blackouts")
public class Blackout {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "resource_id", nullable = false)
    private UUID resourceId;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @Column(nullable = false, length = 200)
    private String reason;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Blackout() {
        // for JPA
    }

    public Blackout(UUID resourceId, Instant startsAt, Instant endsAt, String reason) {
        String cleanReason = reason == null ? "" : reason.strip();
        new Validation()
                .check(startsAt != null && endsAt != null && startsAt.isBefore(endsAt), "endsAt", "must be after startsAt")
                .check(cleanReason.length() <= 200, "reason", "must be at most 200 characters")
                .throwIfInvalid();
        this.resourceId = Objects.requireNonNull(resourceId);
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.reason = cleanReason;
    }

    public UUID getId() {
        return id;
    }

    public UUID getResourceId() {
        return resourceId;
    }

    public Instant getStartsAt() {
        return startsAt;
    }

    public Instant getEndsAt() {
        return endsAt;
    }

    public String getReason() {
        return reason;
    }
}
