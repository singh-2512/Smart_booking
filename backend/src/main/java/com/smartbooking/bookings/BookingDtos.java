package com.smartbooking.bookings;

import com.smartbooking.resources.Resource;
import com.smartbooking.resources.ResourceType;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Request and response bodies of the booking endpoints. */
public final class BookingDtos {

    private BookingDtos() {
    }

    /**
     * {@code POST /api/v1/bookings/holds}. Times must carry an explicit offset
     * ({@code 2026-12-01T10:00:00+05:30} or {@code ...Z}); a bare local time would be ambiguous.
     */
    public record CreateHoldRequest(@NotNull UUID resourceId, @NotNull OffsetDateTime startAt,
            @NotNull OffsetDateTime endAt) {
    }

    public record ResourceSummary(UUID id, String name, ResourceType type, String location, String timezone) {

        static ResourceSummary from(Resource resource) {
            return new ResourceSummary(resource.getId(), resource.getName(), resource.getType(), resource.getLocation(),
                    resource.getZone().getId());
        }
    }

    public record BookingResponse(
            UUID id,
            ResourceSummary resource,
            Instant startAt,
            Instant endAt,
            BookingStatus status,
            Instant holdExpiresAt,
            Instant confirmedAt,
            Instant cancelledAt,
            Instant expiredAt,
            Instant createdAt) {

        static BookingResponse from(Booking booking, Resource resource) {
            return new BookingResponse(booking.getId(), ResourceSummary.from(resource), booking.getStartAt(),
                    booking.getEndAt(), booking.getStatus(),
                    booking.getStatus() == BookingStatus.HELD ? booking.getHoldExpiresAt() : null,
                    booking.getConfirmedAt(), booking.getCancelledAt(), booking.getExpiredAt(), booking.getCreatedAt());
        }
    }
}
