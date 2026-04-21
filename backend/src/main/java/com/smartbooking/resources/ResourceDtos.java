package com.smartbooking.resources;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the resource endpoints (public and administrative). */
public final class ResourceDtos {

    private ResourceDtos() {
    }

    public record PolicyDto(int holdMinutes, int waitlistOfferMinutes, int slotMinutes, int minBookingMinutes,
            int maxBookingMinutes, int bookingHorizonDays, int cancellationCutoffMinutes) {

        static PolicyDto from(BookingPolicy p) {
            return new PolicyDto(p.holdMinutes(), p.waitlistOfferMinutes(), p.slotMinutes(), p.minBookingMinutes(),
                    p.maxBookingMinutes(), p.bookingHorizonDays(), p.cancellationCutoffMinutes());
        }

        BookingPolicy toPolicy() {
            return new BookingPolicy(holdMinutes, waitlistOfferMinutes, slotMinutes, minBookingMinutes,
                    maxBookingMinutes, bookingHorizonDays, cancellationCutoffMinutes);
        }
    }

    /** {@code {"day":"MONDAY","opens":"08:00","closes":"24:00"}}. */
    public record HoursDto(@NotNull DayOfWeek day, @NotBlank String opens, @NotBlank String closes) {

        static HoursDto from(OperatingHours h) {
            return new HoursDto(h.dayOfWeek(), OperatingHours.formatMinute(h.opensMinute()),
                    OperatingHours.formatMinute(h.closesMinute()));
        }
    }

    /**
     * Create or replace a resource. On update, {@code version} must equal the version the
     * administrator last read (optimistic locking): a concurrent edit makes the update fail
     * with 409 instead of silently overwriting the other change.
     */
    public record ResourceRequest(
            @NotBlank @Size(max = 120) String name,
            @Size(max = 2000) String description,
            @NotNull ResourceType type,
            @NotBlank @Size(max = 200) String location,
            int capacity,
            List<@Size(max = 40) String> amenities,
            @NotBlank String timezone,
            @NotNull @Valid PolicyDto policy,
            @NotNull List<@Valid HoursDto> operatingHours,
            Long version) {

        ResourceDetails details() {
            return new ResourceDetails(name, description, type, location, capacity, amenities, timezone);
        }
    }

    /** Catalogue entry (search results). */
    public record ResourceSummary(UUID id, String name, ResourceType type, String location, int capacity,
            List<String> amenities, String timezone, int slotMinutes, boolean active, String photoUrl) {

        static ResourceSummary from(Resource r) {
            return new ResourceSummary(r.getId(), r.getName(), r.getType(), r.getLocation(), r.getCapacity(),
                    r.getAmenities(), r.getZone().getId(), r.getPolicy().slotMinutes(), r.isActive(), photoUrlOf(r));
        }
    }

    public record ResourceDetail(UUID id, String name, String description, ResourceType type, String location,
            int capacity, List<String> amenities, String timezone, boolean active, PolicyDto policy,
            List<HoursDto> operatingHours, long version, String photoUrl) {

        static ResourceDetail from(Resource r) {
            return new ResourceDetail(r.getId(), r.getName(), r.getDescription(), r.getType(), r.getLocation(),
                    r.getCapacity(), r.getAmenities(), r.getZone().getId(), r.isActive(), PolicyDto.from(r.getPolicy()),
                    r.getOperatingHours().stream().map(HoursDto::from).toList(), r.getVersion(), photoUrlOf(r));
        }
    }

    /** Same-origin path of the photograph (the edge serves {@code /media/*}), or null without one. */
    static String photoUrlOf(Resource r) {
        return r.getPhotoKey() == null ? null : "/" + r.getPhotoKey();
    }

    public record BlackoutRequest(@NotNull OffsetDateTime startsAt, @NotNull OffsetDateTime endsAt,
            @Size(max = 200) String reason) {
    }

    public record BlackoutResponse(UUID id, UUID resourceId, Instant startsAt, Instant endsAt, String reason) {

        static BlackoutResponse from(Blackout b) {
            return new BlackoutResponse(b.getId(), b.getResourceId(), b.getStartsAt(), b.getEndsAt(), b.getReason());
        }
    }

    /** Slot states shown in the calendar. Who holds or booked a slot is never revealed. */
    public enum SlotStatus {
        AVAILABLE,
        HELD,
        BOOKED,
        BLACKOUT,
        UNAVAILABLE
    }

    public record Slot(Instant start, Instant end, SlotStatus status) {
    }

    public record Window(Instant start, Instant end) {
    }

    public record AvailabilityDay(LocalDate date, List<Window> openWindows, List<Slot> slots) {
    }

    public record Availability(UUID resourceId, String timezone, int slotMinutes, Instant generatedAt,
            List<AvailabilityDay> days) {
    }
}
