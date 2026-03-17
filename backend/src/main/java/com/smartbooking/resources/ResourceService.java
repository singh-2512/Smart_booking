package com.smartbooking.resources;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.bookings.Booking;
import com.smartbooking.bookings.BookingRepository;
import com.smartbooking.bookings.BookingStatus;
import com.smartbooking.resources.ResourceDtos.Availability;
import com.smartbooking.resources.ResourceDtos.AvailabilityDay;
import com.smartbooking.resources.ResourceDtos.BlackoutRequest;
import com.smartbooking.resources.ResourceDtos.BlackoutResponse;
import com.smartbooking.resources.ResourceDtos.HoursDto;
import com.smartbooking.resources.ResourceDtos.ResourceDetail;
import com.smartbooking.resources.ResourceDtos.ResourceRequest;
import com.smartbooking.resources.ResourceDtos.Slot;
import com.smartbooking.resources.ResourceDtos.SlotStatus;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Resource administration (RES-01…12, AUDIT-01/05), the public catalogue reads, and the
 * availability calendar (RES-13). Availability is a read-only view: it is computed from the
 * same rules the hold transaction enforces, but the database decides at booking time — the
 * response is explicitly not cacheable and may be stale a moment later (UI-14).
 */
@Service
public class ResourceService {

    /** Published after an administrative change commits; the catalogue cache listens (REDIS-T001). */
    public record ResourceChanged(UUID resourceId) {
    }

    static final int MAX_AVAILABILITY_DAYS = 7;

    private final ResourceRepository resources;
    private final BlackoutRepository blackouts;
    private final BookingRepository bookings;
    private final AuditLog audit;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public ResourceService(ResourceRepository resources, BlackoutRepository blackouts, BookingRepository bookings,
            AuditLog audit, TransactionTemplate transactions, ApplicationEventPublisher events, Clock clock) {
        this.resources = resources;
        this.blackouts = blackouts;
        this.bookings = bookings;
        this.audit = audit;
        this.transactions = transactions;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- administration

    public ResourceDetail create(UUID adminId, ResourceRequest request) {
        return transactions.execute(status -> {
            Resource resource = resources.saveAndFlush(
                    new Resource(request.details(), request.policy().toPolicy(), hours(request.operatingHours())));
            audit.record(adminId, AuditAction.RESOURCE_CREATED, "resource", resource.getId(),
                    Map.of("name", resource.getName()));
            events.publishEvent(new ResourceChanged(resource.getId()));
            return ResourceDetail.from(resource);
        });
    }

    public ResourceDetail update(UUID adminId, UUID id, ResourceRequest request) {
        return transactions.execute(status -> {
            Resource resource = load(id, true);
            if (request.version() == null || request.version() != resource.getVersion()) {
                throw new ApiException(ProblemType.RESOURCE_MODIFIED,
                        "This resource was changed by someone else. Reload it and apply your changes again.",
                        Map.of("currentVersion", resource.getVersion()));
            }
            // Hours must fit the new grid, so the policy is applied with the new hours in place.
            List<OperatingHours> newHours = hours(request.operatingHours());
            resource.applyDetails(request.details());
            resource.replaceOperatingHours(List.of());
            resource.replacePolicy(request.policy().toPolicy());
            resource.replaceOperatingHours(newHours);
            resources.saveAndFlush(resource);
            audit.record(adminId, AuditAction.RESOURCE_UPDATED, "resource", id, Map.of("name", resource.getName()));
            events.publishEvent(new ResourceChanged(id));
            return ResourceDetail.from(resource);
        });
    }

    /**
     * Disabled resources disappear from the catalogue and refuse new holds
     * ({@code RESOURCE_INACTIVE}); existing bookings are kept, and an administrator may cancel
     * them individually.
     */
    public ResourceDetail setActive(UUID adminId, UUID id, boolean active) {
        return transactions.execute(status -> {
            Resource resource = load(id, true);
            if (resource.isActive() != active) {
                if (active) {
                    resource.activate();
                } else {
                    resource.deactivate();
                }
                resources.saveAndFlush(resource);
                audit.record(adminId, active ? AuditAction.RESOURCE_ENABLED : AuditAction.RESOURCE_DISABLED,
                        "resource", id, Map.of());
                events.publishEvent(new ResourceChanged(id));
            }
            return ResourceDetail.from(resource);
        });
    }

    public BlackoutResponse addBlackout(UUID adminId, UUID resourceId, BlackoutRequest request) {
        return transactions.execute(status -> {
            load(resourceId, true);
            Blackout blackout = blackouts.saveAndFlush(new Blackout(resourceId, request.startsAt().toInstant(),
                    request.endsAt().toInstant(), request.reason()));
            audit.record(adminId, AuditAction.BLACKOUT_CREATED, "resource", resourceId, Map.of(
                    "blackoutId", blackout.getId().toString(), "startsAt", blackout.getStartsAt().toString(),
                    "endsAt", blackout.getEndsAt().toString()));
            events.publishEvent(new ResourceChanged(resourceId));
            return BlackoutResponse.from(blackout);
        });
    }

    public void deleteBlackout(UUID adminId, UUID resourceId, UUID blackoutId) {
        transactions.executeWithoutResult(status -> {
            Blackout blackout = blackouts.findById(blackoutId)
                    .filter(b -> b.getResourceId().equals(resourceId))
                    .orElseThrow(() -> new ApiException(ProblemType.NOT_FOUND, "Blackout not found."));
            blackouts.delete(blackout);
            audit.record(adminId, AuditAction.BLACKOUT_DELETED, "resource", resourceId,
                    Map.of("blackoutId", blackoutId.toString()));
            events.publishEvent(new ResourceChanged(resourceId));
        });
    }

    public List<BlackoutResponse> blackouts(UUID resourceId, Instant from, Instant to) {
        return transactions.execute(status -> {
            load(resourceId, true);
            return blackouts.findOverlapping(resourceId, from, to).stream().map(BlackoutResponse::from).toList();
        });
    }

    // ---------------------------------------------------------------- reads

    /** Customers only see active resources; administrators see all. */
    public ResourceDetail detail(UUID id, boolean includeInactive) {
        return transactions.execute(status -> ResourceDetail.from(load(id, includeInactive)));
    }

    /**
     * Slots of {@code slotMinutes} inside each opening window for {@code days} local dates from
     * {@code firstDate} (default: today in the resource's zone). Windows come from
     * {@link OperatingSchedule}, so DST days have 23 or 25 hours of slots. Status precedence:
     * past or beyond the horizon → UNAVAILABLE; blackout → BLACKOUT; confirmed → BOOKED; an
     * unexpired hold → HELD; otherwise AVAILABLE. Holds whose expiry has passed show as
     * AVAILABLE: the next hold transaction expires them.
     */
    public Availability availability(UUID resourceId, LocalDate firstDate, int days) {
        if (days < 1 || days > MAX_AVAILABILITY_DAYS) {
            throw ApiException.validation(List.of(Map.of("field", "days", "message",
                    "must be between 1 and " + MAX_AVAILABILITY_DAYS)));
        }
        return transactions.execute(status -> {
            Resource resource = load(resourceId, false);
            Instant now = clock.instant();
            LocalDate start = firstDate != null ? firstDate : now.atZone(resource.getZone()).toLocalDate();
            Instant rangeStart = start.atStartOfDay(resource.getZone()).toInstant();
            Instant rangeEnd = start.plusDays(days).atStartOfDay(resource.getZone()).toInstant();
            List<Booking> active = bookings.findActiveOverlapping(resourceId, rangeStart, rangeEnd);
            List<Blackout> closures = blackouts.findOverlapping(resourceId, rangeStart, rangeEnd);
            Instant horizon = now.plus(Duration.ofDays(resource.getPolicy().bookingHorizonDays()));
            Duration slot = Duration.ofMinutes(resource.getPolicy().slotMinutes());

            List<AvailabilityDay> result = new ArrayList<>();
            for (int d = 0; d < days; d++) {
                LocalDate date = start.plusDays(d);
                List<ResourceDtos.Window> windows = new ArrayList<>();
                List<Slot> slots = new ArrayList<>();
                for (OperatingSchedule.Window w : OperatingSchedule.windowsOn(resource, date)) {
                    windows.add(new ResourceDtos.Window(w.start(), w.end()));
                    for (Instant s = w.start(); !s.plus(slot).isAfter(w.end()); s = s.plus(slot)) {
                        Instant e = s.plus(slot);
                        slots.add(new Slot(s, e, status(s, e, now, horizon, active, closures)));
                    }
                }
                result.add(new AvailabilityDay(date, windows, slots));
            }
            return new Availability(resourceId, resource.getZone().getId(), resource.getPolicy().slotMinutes(), now,
                    result);
        });
    }

    private static SlotStatus status(Instant start, Instant end, Instant now, Instant horizon, List<Booking> active,
            List<Blackout> closures) {
        if (start.isBefore(now) || start.isAfter(horizon)) {
            return SlotStatus.UNAVAILABLE;
        }
        if (closures.stream().anyMatch(b -> b.getStartsAt().isBefore(end) && start.isBefore(b.getEndsAt()))) {
            return SlotStatus.BLACKOUT;
        }
        boolean held = false;
        for (Booking b : active) {
            if (b.getStartAt().isBefore(end) && start.isBefore(b.getEndAt())) {
                if (b.getStatus() == BookingStatus.CONFIRMED) {
                    return SlotStatus.BOOKED;
                }
                held |= !b.isHoldExpired(now);
            }
        }
        return held ? SlotStatus.HELD : SlotStatus.AVAILABLE;
    }

    private Resource load(UUID id, boolean includeInactive) {
        return resources.findWithHoursById(id)
                .filter(r -> includeInactive || r.isActive())
                .orElseThrow(() -> new ApiException(ProblemType.NOT_FOUND, "Resource not found."));
    }

    private static List<OperatingHours> hours(List<HoursDto> dtos) {
        List<OperatingHours> result = new ArrayList<>();
        List<Map<String, String>> errors = new ArrayList<>();
        for (int i = 0; i < dtos.size(); i++) {
            HoursDto dto = dtos.get(i);
            try {
                result.add(OperatingHours.of(dto.day(), dto.opens(), dto.closes()));
            } catch (DateTimeException e) {
                errors.add(Map.of("field", "operatingHours[" + i + "]", "message", "times must be HH:mm (24:00 allowed for closing)"));
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return result;
    }
}
