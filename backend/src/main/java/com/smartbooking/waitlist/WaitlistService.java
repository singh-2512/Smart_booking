package com.smartbooking.waitlist;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.bookings.Booking;
import com.smartbooking.bookings.BookingDtos.BookingResponse;
import com.smartbooking.bookings.BookingRepository;
import com.smartbooking.bookings.BookingService;
import com.smartbooking.bookings.BookingStatus;
import com.smartbooking.bookings.ResourceLocks;
import com.smartbooking.bookings.SlotReleaseListener;
import com.smartbooking.outbox.EventTypes;
import com.smartbooking.outbox.Outbox;
import com.smartbooking.persistence.ConstraintViolations;
import com.smartbooking.resources.BlackoutRepository;
import com.smartbooking.resources.BookingWindowReason;
import com.smartbooking.resources.BookingWindowValidator;
import com.smartbooking.resources.Resource;
import com.smartbooking.resources.ResourceRepository;
import com.smartbooking.users.UserRepository;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Waitlist (WAIT-01…12) with atomic promotion (D-04).
 *
 * <p>{@link #onSlotReleased} runs inside every transaction that frees capacity — a cancellation,
 * a hold or offer expiring, an offer being declined — after the booking's new status has been
 * flushed and while the per-resource advisory lock ({@link ResourceLocks}) is held. It offers
 * the freed time to waiting entries in FIFO order, each only for its exact interval and only if
 * that interval is now entirely free. Because the offer is created in the same transaction, no
 * other request can see the interval as free in between; the exclusion constraint remains the
 * final defence.
 */
@Service
public class WaitlistService implements SlotReleaseListener {

    static final String ONE_ACTIVE_ENTRY_INDEX = "waitlist_one_active_entry_idx";

    private final WaitlistRepository entries;
    private final BookingRepository bookings;
    private final ResourceRepository resources;
    private final BlackoutRepository blackouts;
    private final UserRepository users;
    private final BookingWindowValidator windowValidator;
    private final BookingService bookingService;
    private final ResourceLocks resourceLocks;
    private final AuditLog audit;
    private final Outbox outbox;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public WaitlistService(WaitlistRepository entries, BookingRepository bookings, ResourceRepository resources,
            BlackoutRepository blackouts, UserRepository users, BookingWindowValidator windowValidator,
            @Lazy BookingService bookingService, ResourceLocks resourceLocks, AuditLog audit, Outbox outbox,
            TransactionTemplate transactions, Clock clock) {
        this.entries = entries;
        this.bookings = bookings;
        this.resources = resources;
        this.blackouts = blackouts;
        this.users = users;
        this.windowValidator = windowValidator;
        this.bookingService = bookingService;
        this.resourceLocks = resourceLocks;
        this.audit = audit;
        this.outbox = outbox;
        this.transactions = transactions;
        this.clock = clock;
    }

    public record JoinRequest(UUID resourceId, OffsetDateTime startAt, OffsetDateTime endAt) {
    }

    public record EntryResponse(UUID id, UUID resourceId, String resourceName, String timezone, Instant startAt,
            Instant endAt, WaitlistEntry.Status status, UUID offeredBookingId, Instant offerExpiresAt,
            Instant createdAt) {
    }

    // ------------------------------------------------------------------ customer operations

    /**
     * Joins the waitlist for an interval that is bookable by the resource's rules but currently
     * taken (WAIT-01). A free interval is refused (409 {@code slot-available}): book it instead.
     */
    public EntryResponse join(UUID userId, JoinRequest request) {
        try {
            return transactions.execute(status -> {
                if (!users.findById(userId).map(u -> u.isEmailVerified()).orElse(false)) {
                    throw new ApiException(ProblemType.EMAIL_NOT_VERIFIED,
                            "Verify your email address before joining a waitlist.");
                }
                Resource resource = resources.findWithHoursById(request.resourceId())
                        .orElseThrow(() -> new ApiException(ProblemType.NOT_FOUND, "Resource not found."));
                Instant start = request.startAt().toInstant();
                Instant end = request.endAt().toInstant();
                windowValidator.requireBookable(resource, start, end);
                resourceLocks.lockForBookingWrites(resource.getId());
                Instant now = clock.instant();
                List<Booking> blocking = blocking(resource.getId(), start, end, now);
                if (blocking.isEmpty()) {
                    throw new ApiException(ProblemType.SLOT_AVAILABLE,
                            "This time is available. Place a hold instead of joining the waitlist.");
                }
                if (blocking.stream().anyMatch(b -> b.getUserId().equals(userId))) {
                    throw new ApiException(ProblemType.WAITLIST_STATE_CONFLICT,
                            "You already hold or booked this time.");
                }
                WaitlistEntry entry = entries.saveAndFlush(new WaitlistEntry(resource.getId(), userId, start, end));
                audit.record(userId, AuditAction.WAITLIST_JOINED, "waitlist", entry.getId(),
                        Map.of("resourceId", resource.getId().toString(), "startAt", start.toString(),
                                "endAt", end.toString()));
                return response(entry, resource);
            });
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.violates(e, ONE_ACTIVE_ENTRY_INDEX)) {
                throw new ApiException(ProblemType.WAITLIST_DUPLICATE, "You are already on the waitlist for this time.");
            }
            throw e;
        }
    }

    public EntryResponse get(UUID userId, UUID entryId) {
        return transactions.execute(status -> {
            WaitlistEntry entry = entries.findByIdAndUserId(entryId, userId).orElseThrow(WaitlistService::notFound);
            return response(entry, resources.findById(entry.getResourceId()).orElseThrow());
        });
    }

    public Page<EntryResponse> mine(UUID userId, Pageable pageable) {
        return transactions.execute(status -> {
            Page<WaitlistEntry> page = entries.findByUserIdOrderByCreatedAtDesc(userId, pageable);
            Map<UUID, Resource> byId = new HashMap<>();
            resources.findAllById(page.map(WaitlistEntry::getResourceId).toSet()).forEach(r -> byId.put(r.getId(), r));
            return page.map(e -> response(e, byId.get(e.getResourceId())));
        });
    }

    /** Leaves the waitlist; an open offer is released and passed to the next waiter. */
    public EntryResponse cancel(UUID userId, UUID entryId) {
        return transactions.execute(status -> {
            WaitlistEntry entry = lockedEntry(userId, entryId);
            UUID offered = entry.getStatus() == WaitlistEntry.Status.OFFERED ? entry.getOfferedBookingId() : null;
            entry.cancel();
            entries.saveAndFlush(entry);
            audit.record(userId, AuditAction.WAITLIST_CANCELLED, "waitlist", entry.getId(), Map.of());
            if (offered != null) {
                bookingService.cancel(userId, offered, false);
            }
            return response(entry, resources.findById(entry.getResourceId()).orElseThrow());
        });
    }

    /** Accepts an offer: confirms the offered hold (409 {@code hold-expired} after the offer expired). */
    public BookingResponse accept(UUID userId, UUID entryId) {
        return transactions.execute(status -> {
            WaitlistEntry entry = lockedEntry(userId, entryId);
            entry.accept();
            BookingResponse confirmed = bookingService.confirm(userId, entry.getOfferedBookingId());
            entries.saveAndFlush(entry);
            audit.record(userId, AuditAction.WAITLIST_OFFER_ACCEPTED, "waitlist", entry.getId(),
                    Map.of("bookingId", entry.getOfferedBookingId().toString()));
            return confirmed;
        });
    }

    /** Declines an offer: the hold is released and offered to the next waiter in the same transaction. */
    public EntryResponse decline(UUID userId, UUID entryId) {
        return transactions.execute(status -> {
            WaitlistEntry entry = lockedEntry(userId, entryId);
            entry.decline();
            entries.saveAndFlush(entry);
            audit.record(userId, AuditAction.WAITLIST_OFFER_DECLINED, "waitlist", entry.getId(), Map.of());
            bookingService.cancel(userId, entry.getOfferedBookingId(), false);
            return response(entry, resources.findById(entry.getResourceId()).orElseThrow());
        });
    }

    /** Expires waiting entries whose interval has started (worker, BOOK-T005). Returns how many. */
    public int expireLapsedEntries(int limit) {
        Integer expired = transactions.execute(status -> {
            Instant now = clock.instant();
            List<WaitlistEntry> lapsed = entries.lockLapsedWaiting(now, limit);
            for (WaitlistEntry entry : lapsed) {
                entry.expire();
                entries.saveAndFlush(entry);
                audit.record(null, AuditAction.WAITLIST_ENTRY_EXPIRED, "waitlist", entry.getId(),
                        Map.of("reason", "interval started"));
            }
            return lapsed.size();
        });
        return expired == null ? 0 : expired;
    }

    // ------------------------------------------------------------------ promotion (D-04)

    @Override
    public void onSlotReleased(Booking released, Instant now) {
        entries.lockOpenOfferForBooking(released.getId()).ifPresent(offer -> {
            // The offered hold itself was released: it expired, or the waiter cancelled it directly.
            boolean expired = released.getStatus() == BookingStatus.EXPIRED;
            if (expired) {
                offer.expire();
            } else {
                offer.decline();
            }
            entries.saveAndFlush(offer);
            AuditAction action = expired ? AuditAction.WAITLIST_OFFER_EXPIRED : AuditAction.WAITLIST_OFFER_DECLINED;
            audit.record(null, action, "waitlist", offer.getId(), Map.of("bookingId", released.getId().toString()));
            if (action == AuditAction.WAITLIST_OFFER_EXPIRED) {
                outbox.enqueue(EventTypes.WAITLIST_OFFER_EXPIRED, "waitlist", offer.getId(), payload(offer));
            }
        });
        promote(released.getResourceId(), released.getStartAt(), released.getEndAt(), now);
    }

    /**
     * Offers {@code [from, to)} to waiting entries, oldest first. An entry is offered only its
     * own exact interval and only if nothing active overlaps it any more (WAIT-11); entries whose
     * interval has started, or that the resource rules no longer allow, are expired.
     */
    void promote(UUID resourceId, Instant from, Instant to, Instant now) {
        List<WaitlistEntry> candidates = entries.lockWaitingOverlapping(resourceId, from, to);
        if (candidates.isEmpty()) {
            return;
        }
        Resource resource = resources.findWithHoursById(resourceId).orElseThrow();
        for (WaitlistEntry entry : candidates) {
            List<BookingWindowReason> reasons = BookingWindowValidator.violations(resource, entry.getStartAt(),
                    entry.getEndAt(), blackouts.findOverlapping(resourceId, entry.getStartAt(), entry.getEndAt()), now);
            if (!reasons.isEmpty()) {
                entry.expire();
                entries.saveAndFlush(entry);
                audit.record(null, AuditAction.WAITLIST_OFFER_EXPIRED, "waitlist", entry.getId(),
                        Map.of("reasons", reasons.stream().map(Enum::name).toList()));
                continue;
            }
            if (!blocking(resourceId, entry.getStartAt(), entry.getEndAt(), now).isEmpty()) {
                continue; // still (partly) taken — including by an offer made earlier in this loop
            }
            Booking offerHold = bookings.saveAndFlush(Booking.hold(resourceId, entry.getUserId(), entry.getStartAt(),
                    entry.getEndAt(), now, resource.getPolicy().waitlistOfferDuration()));
            entry.offer(offerHold.getId(), offerHold.getHoldExpiresAt());
            entries.saveAndFlush(entry);
            audit.record(null, AuditAction.WAITLIST_OFFERED, "waitlist", entry.getId(),
                    Map.of("bookingId", offerHold.getId().toString()));
            audit.record(entry.getUserId(), AuditAction.HOLD_CREATED, "booking", offerHold.getId(),
                    Map.of("source", "waitlist", "waitlistEntryId", entry.getId().toString()));
            outbox.enqueue(EventTypes.WAITLIST_OFFERED, "waitlist", entry.getId(), payload(entry));
        }
    }

    /** Active bookings overlapping the interval, ignoring holds whose expiry has passed. */
    private List<Booking> blocking(UUID resourceId, Instant start, Instant end, Instant now) {
        return bookings.findActiveOverlapping(resourceId, start, end).stream()
                .filter(b -> b.getStatus() == BookingStatus.CONFIRMED || !b.isHoldExpired(now))
                .toList();
    }

    /** Lock order as everywhere: resource advisory lock first, then the entry row. */
    private WaitlistEntry lockedEntry(UUID userId, UUID entryId) {
        UUID resourceId = entries.findByIdAndUserId(entryId, userId).map(WaitlistEntry::getResourceId)
                .orElseThrow(WaitlistService::notFound);
        resourceLocks.lockForBookingWrites(resourceId);
        return entries.lockByIdAndUserId(entryId, userId).orElseThrow(WaitlistService::notFound);
    }

    private static Map<String, Object> payload(WaitlistEntry entry) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("waitlistEntryId", entry.getId().toString());
        payload.put("resourceId", entry.getResourceId().toString());
        payload.put("userId", entry.getUserId().toString());
        payload.put("startAt", Outbox.iso(entry.getStartAt()));
        payload.put("endAt", Outbox.iso(entry.getEndAt()));
        payload.put("bookingId", entry.getOfferedBookingId() == null ? null : entry.getOfferedBookingId().toString());
        payload.put("offerExpiresAt", Outbox.iso(entry.getOfferExpiresAt()));
        return payload;
    }

    private static EntryResponse response(WaitlistEntry e, Resource r) {
        return new EntryResponse(e.getId(), e.getResourceId(), r.getName(), r.getZone().getId(), e.getStartAt(),
                e.getEndAt(), e.getStatus(), e.getOfferedBookingId(), e.getOfferExpiresAt(), e.getCreatedAt());
    }

    private static ApiException notFound() {
        return new ApiException(ProblemType.NOT_FOUND, "Waitlist entry not found.");
    }
}
