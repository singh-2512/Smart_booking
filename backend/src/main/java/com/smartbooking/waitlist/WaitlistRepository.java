package com.smartbooking.waitlist;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WaitlistRepository extends JpaRepository<WaitlistEntry, UUID> {

    Optional<WaitlistEntry> findByIdAndUserId(UUID id, UUID userId);

    Page<WaitlistEntry> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM WaitlistEntry w WHERE w.id = :id AND w.userId = :userId")
    Optional<WaitlistEntry> lockByIdAndUserId(@Param("id") UUID id, @Param("userId") UUID userId);

    /** The entry whose offer is this booking, if it is still an open offer. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM WaitlistEntry w WHERE w.offeredBookingId = :bookingId AND w.status = 'OFFERED'")
    Optional<WaitlistEntry> lockOpenOfferForBooking(@Param("bookingId") UUID bookingId);

    /**
     * Waiting entries whose interval overlaps {@code [from, to)}, oldest first, locked
     * {@code FOR UPDATE}. Deliberately <b>not</b> {@code SKIP LOCKED}: skipping a locked entry
     * would let a younger waiter jump the queue (WAIT-03, WAIT-12).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT w FROM WaitlistEntry w
            WHERE w.resourceId = :resourceId AND w.status = 'WAITING' AND w.startAt < :to AND w.endAt > :from
            ORDER BY w.createdAt, w.id
            """)
    List<WaitlistEntry> lockWaitingOverlapping(@Param("resourceId") UUID resourceId, @Param("from") Instant from,
            @Param("to") Instant to);

    /**
     * Waiting entries whose interval has started: they can no longer be offered (BOOK-T005).
     * {@code SKIP LOCKED} is safe here — unlike promotion, order does not matter for expiry, and a
     * row locked by a promotion is re-examined on the next run.
     */
    @Query(value = """
            SELECT * FROM waitlist_entries
            WHERE status = 'WAITING' AND start_at <= CAST(:now AS timestamptz)
            ORDER BY start_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<WaitlistEntry> lockLapsedWaiting(@Param("now") Instant now, @Param("limit") int limit);
}
