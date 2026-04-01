package com.smartbooking.bookings;

import com.smartbooking.audit.AuditAction;
import com.smartbooking.audit.AuditLog;
import com.smartbooking.bookings.BookingDtos.BookingResponse;
import com.smartbooking.bookings.BookingDtos.CreateHoldRequest;
import com.smartbooking.idempotency.IdempotencyService;
import com.smartbooking.outbox.EventTypes;
import com.smartbooking.outbox.Outbox;
import com.smartbooking.persistence.ConstraintViolations;
import com.smartbooking.resources.BookingWindowValidator;
import com.smartbooking.resources.Resource;
import com.smartbooking.resources.ResourceRepository;
import com.smartbooking.users.User;
import com.smartbooking.users.UserRepository;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Hold, confirm, cancel and read reservations (BOOK-02…04, CONC-03/04, IDEM, AUDIT, OUTBOX).
 *
 * <p>Hold transaction, in order: idempotency record → verified-email gate (D-05) → resource
 * rules ({@link BookingWindowValidator}) → expire stale overlapping holds under row locks →
 * insert the hold (the exclusion constraint decides any conflict) → audit + outbox rows →
 * store the response for replays → commit. A conflict aborts the whole transaction; it is
 * translated to 409 only <em>after</em> the rollback, because PostgreSQL refuses further
 * statements in a transaction whose statement failed.
 */
@Service
public class BookingService {

    static final String EXCLUSION_CONSTRAINT = "no_overlapping_active_bookings";

    private final BookingRepository bookings;
    private final ResourceRepository resources;
    private final UserRepository users;
    private final BookingWindowValidator windowValidator;
    private final IdempotencyService idempotency;
    private final AuditLog audit;
    private final Outbox outbox;
    private final List<SlotReleaseListener> releaseListeners;
    private final ResourceLocks resourceLocks;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Counter conflicts;

    public BookingService(BookingRepository bookings, ResourceRepository resources, UserRepository users,
            BookingWindowValidator windowValidator, IdempotencyService idempotency, AuditLog audit, Outbox outbox,
            List<SlotReleaseListener> releaseListeners, ResourceLocks resourceLocks, TransactionTemplate transactions,
            Clock clock, MeterRegistry meters) {
        this.bookings = bookings;
        this.resources = resources;
        this.users = users;
        this.windowValidator = windowValidator;
        this.idempotency = idempotency;
        this.audit = audit;
        this.outbox = outbox;
        this.releaseListeners = releaseListeners;
        this.resourceLocks = resourceLocks;
        this.transactions = transactions;
        this.clock = clock;
        this.conflicts = Counter.builder("booking.conflicts")
                .description("Hold requests rejected by the no-overlap exclusion constraint")
                .register(meters);
    }

    public IdempotencyService.Result createHold(UUID userId, CreateHoldRequest request, String idempotencyKey) {
        releaseStaleHolds(request);
        try {
            return idempotency.execute(userId, "bookings.hold", idempotencyKey, request, () -> {
                Booking hold = placeHold(userId, request);
                Resource resource = resources.findById(hold.getResourceId()).orElseThrow();
                return new IdempotencyService.Outcome(HttpStatus.CREATED.value(), BookingResponse.from(hold, resource));
            });
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.violates(e, EXCLUSION_CONSTRAINT)) {
                conflicts.increment();
                throw new ApiException(ProblemType.BOOKING_CONFLICT,
                        "This time is already held or booked. Choose another slot or join the waitlist.",
                        Map.of("resourceId", request.resourceId().toString()));
            }
            throw e;
        }
    }

    /**
     * Expires stale holds overlapping the request in a short transaction of its own, before the
     * hold transaction. Their release (and any waitlist offer it triggers, D-04) must commit even
     * if the hold that follows conflicts; inside the hold transaction a conflict would roll the
     * expiry back and leave the waitlist stuck until the worker runs. Skipped without locking
     * when nothing overlapping is stale (the common case).
     */
    private void releaseStaleHolds(CreateHoldRequest request) {
        Instant start = request.startAt().toInstant();
        Instant end = request.endAt().toInstant();
        if (!start.isBefore(end)) {
            return; // invalid interval: the hold transaction reports it
        }
        transactions.executeWithoutResult(status -> {
            Instant now = clock.instant();
            boolean anyStale = bookings.findActiveOverlapping(request.resourceId(), start, end).stream()
                    .anyMatch(b -> b.isHoldExpired(now));
            if (!anyStale) {
                return;
            }
            resourceLocks.lockForBookingWrites(request.resourceId());
            for (Booking stale : bookings.lockStaleOverlappingHolds(request.resourceId(), start, end, now)) {
                expireHold(stale, now);
            }
        });
    }

    /** Runs inside the idempotency transaction. */
    private Booking placeHold(UUID userId, CreateHoldRequest request) {
        requireVerified(userId);
        Resource resource = resources.findWithHoursById(request.resourceId())
                .orElseThrow(() -> new ApiException(ProblemType.NOT_FOUND, "Resource not found."));
        Instant start = request.startAt().toInstant();
        Instant end = request.endAt().toInstant();
        windowValidator.requireBookable(resource, start, end);

        // Queue behind other booking writes on this resource (see ResourceLocks) before any row lock.
        resourceLocks.lockForBookingWrites(resource.getId());
        Instant now = clock.instant();
        for (Booking stale : bookings.lockStaleOverlappingHolds(resource.getId(), start, end, now)) {
            expireHold(stale, now);
        }
        Duration holdDuration = resource.getPolicy().holdDuration();
        Booking hold = bookings.saveAndFlush(Booking.hold(resource.getId(), userId, start, end, now, holdDuration));

        audit.record(userId, AuditAction.HOLD_CREATED, "booking", hold.getId(), Map.of(
                "resourceId", resource.getId().toString(), "startAt", start.toString(), "endAt", end.toString(),
                "holdExpiresAt", hold.getHoldExpiresAt().toString()));
        outbox.enqueue(EventTypes.BOOKING_HELD, "booking", hold.getId(), eventPayload(hold));
        return hold;
    }

    /**
     * Marks an expired hold {@code EXPIRED} and releases its slot. Used by the hold transaction
     * (CONC-03) and by the expiry worker (BOOK-04); the caller holds the resource lock
     * ({@link ResourceLocks}) and the row lock.
     */
    public void expireHold(Booking hold, Instant now) {
        hold.expire(now);
        bookings.saveAndFlush(hold);
        audit.record(null, AuditAction.HOLD_EXPIRED, "booking", hold.getId(),
                Map.of("resourceId", hold.getResourceId().toString()));
        outbox.enqueue(EventTypes.HOLD_EXPIRED, "booking", hold.getId(), eventPayload(hold));
        releaseListeners.forEach(listener -> listener.onSlotReleased(hold, now));
    }

    /**
     * Expires one hold found by the expiry worker (BOOK-04), in its own transaction, with the
     * same lock order as every booking write: resource lock first, then the row. The row is
     * re-checked under the lock, so a hold confirmed or cancelled meanwhile (or expired by another
     * worker or by a hold request) is left alone. Promotion of the next waiter runs in this
     * transaction (D-04). Returns whether this call expired it.
     */
    public boolean expireDueHold(UUID bookingId, UUID resourceId) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            resourceLocks.lockForBookingWrites(resourceId);
            Instant now = clock.instant();
            Optional<Booking> hold = bookings.lockById(bookingId).filter(b -> b.isHoldExpired(now));
            hold.ifPresent(h -> expireHold(h, now));
            return hold.isPresent();
        }));
    }

    public BookingResponse confirm(UUID userId, UUID bookingId) {
        return transactions.execute(status -> {
            requireVerified(userId);
            Booking booking = bookings.lockByIdAndUserId(bookingId, userId).orElseThrow(BookingService::notFound);
            if (booking.getStatus() != BookingStatus.CONFIRMED) {
                Instant now = clock.instant();
                booking.confirm(now);
                bookings.saveAndFlush(booking);
                audit.record(userId, AuditAction.BOOKING_CONFIRMED, "booking", booking.getId(),
                        Map.of("resourceId", booking.getResourceId().toString()));
                outbox.enqueue(EventTypes.BOOKING_CONFIRMED, "booking", booking.getId(), eventPayload(booking));
            }
            return BookingResponse.from(booking, resources.findById(booking.getResourceId()).orElseThrow());
        });
    }

    /**
     * Cancels the caller's booking (BOOK-02 step 8). Holds can always be released; a confirmed
     * booking only until {@code cancellation_cutoff_minutes} before it starts. Administrators
     * bypass the cut-off ({@code asAdmin}) and may cancel any booking.
     */
    public BookingResponse cancel(UUID actorId, UUID bookingId, boolean asAdmin) {
        return transactions.execute(status -> {
            UUID resourceId = (asAdmin ? bookings.findById(bookingId) : bookings.findByIdAndUserId(bookingId, actorId))
                    .map(Booking::getResourceId).orElseThrow(BookingService::notFound);
            // Same lock order as the hold transaction: resource lock first, then the booking row.
            resourceLocks.lockForBookingWrites(resourceId);
            Booking booking = (asAdmin ? bookings.lockById(bookingId) : bookings.lockByIdAndUserId(bookingId, actorId))
                    .orElseThrow(BookingService::notFound);
            Resource resource = resources.findById(booking.getResourceId()).orElseThrow();
            if (booking.getStatus() == BookingStatus.CANCELLED) {
                return BookingResponse.from(booking, resource);
            }
            Instant now = clock.instant();
            if (!asAdmin && booking.getStatus() == BookingStatus.CONFIRMED) {
                Instant cutoff = booking.getStartAt()
                        .minus(Duration.ofMinutes(resource.getPolicy().cancellationCutoffMinutes()));
                if (!now.isBefore(cutoff)) {
                    throw new ApiException(ProblemType.CANCELLATION_WINDOW_CLOSED,
                            "This booking can no longer be cancelled.", Map.of("cancellableUntil", cutoff.toString()));
                }
            }
            boolean wasActive = booking.getStatus().isActive();
            booking.cancel(now, actorId);
            bookings.saveAndFlush(booking);
            audit.record(actorId, AuditAction.BOOKING_CANCELLED, "booking", booking.getId(),
                    Map.of("resourceId", booking.getResourceId().toString(), "byAdministrator", asAdmin));
            outbox.enqueue(EventTypes.BOOKING_CANCELLED, "booking", booking.getId(), eventPayload(booking));
            if (wasActive) {
                releaseListeners.forEach(listener -> listener.onSlotReleased(booking, now));
            }
            return BookingResponse.from(booking, resource);
        });
    }

    /** Owners see their own bookings; administrators see any. Others get 404, not 403 (no existence leak). */
    public BookingResponse get(UUID userId, boolean isAdmin, UUID bookingId) {
        return transactions.execute(status -> {
            Booking booking = (isAdmin ? bookings.findById(bookingId) : bookings.findByIdAndUserId(bookingId, userId))
                    .orElseThrow(BookingService::notFound);
            return BookingResponse.from(booking, resources.findById(booking.getResourceId()).orElseThrow());
        });
    }

    /** Upcoming (ends in the future, soonest first) or past (most recent first) bookings of the caller. */
    public Page<BookingResponse> mine(UUID userId, boolean upcoming, Pageable pageable) {
        return transactions.execute(status -> {
            Instant now = clock.instant();
            Page<Booking> page = upcoming
                    ? bookings.findByUserIdAndEndAtAfterOrderByStartAtAsc(userId, now, pageable)
                    : bookings.findByUserIdAndEndAtLessThanEqualOrderByStartAtDesc(userId, now, pageable);
            Map<UUID, Resource> byId = new HashMap<>();
            resources.findAllById(page.map(Booking::getResourceId).toSet()).forEach(r -> byId.put(r.getId(), r));
            return page.map(b -> BookingResponse.from(b, byId.get(b.getResourceId())));
        });
    }

    private void requireVerified(UUID userId) {
        User user = users.findById(userId).orElseThrow(() -> new ApiException(ProblemType.AUTHENTICATION_REQUIRED,
                "The account for this token no longer exists."));
        if (!user.isEmailVerified()) {
            throw new ApiException(ProblemType.EMAIL_NOT_VERIFIED,
                    "Verify your email address before booking. Check your inbox or request a new link.");
        }
    }

    static Map<String, Object> eventPayload(Booking booking) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("bookingId", booking.getId().toString());
        payload.put("resourceId", booking.getResourceId().toString());
        payload.put("userId", booking.getUserId().toString());
        payload.put("startAt", Outbox.iso(booking.getStartAt()));
        payload.put("endAt", Outbox.iso(booking.getEndAt()));
        payload.put("status", booking.getStatus().name());
        payload.put("holdExpiresAt", Outbox.iso(booking.getHoldExpiresAt()));
        return payload;
    }

    private static ApiException notFound() {
        return new ApiException(ProblemType.NOT_FOUND, "Booking not found.");
    }
}
