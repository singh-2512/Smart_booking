package com.smartbooking.bookings;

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

public interface BookingRepository extends JpaRepository<Booking, UUID> {

    /** Ownership-scoped lookup: another user's booking is indistinguishable from a missing one. */
    Optional<Booking> findByIdAndUserId(UUID id, UUID userId);

    Page<Booking> findByUserIdAndEndAtAfterOrderByStartAtAsc(UUID userId, Instant now, Pageable pageable);

    Page<Booking> findByUserIdAndEndAtLessThanEqualOrderByStartAtDesc(UUID userId, Instant now, Pageable pageable);

    /**
     * Row lock for confirm/cancel ({@code SELECT ... FOR UPDATE}). Serialises a confirmation
     * with the expiry worker and with a concurrent cancellation of the same booking: whoever
     * locks second sees the first one's committed status.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id AND b.userId = :userId")
    Optional<Booking> lockByIdAndUserId(@Param("id") UUID id, @Param("userId") UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> lockById(@Param("id") UUID id);

    /**
     * Holds on {@code resourceId} that overlap {@code [start, end)} and whose expiry has passed,
     * locked {@code FOR UPDATE} (CONC-03). Run inside the hold transaction before inserting:
     * the caller expires them so they stop blocking the interval. If another transaction
     * expires or confirms one concurrently, the lock makes this one wait and PostgreSQL
     * re-checks the {@code WHERE} clause against the committed row, so a row is never expired
     * twice or expired after being confirmed.
     */
    @Query(value = """
            SELECT * FROM bookings
            WHERE resource_id = :resourceId
              AND status = 'HELD'
              AND hold_expires_at <= CAST(:now AS timestamptz)
              AND tstzrange(start_at, end_at, '[)') && tstzrange(CAST(:start AS timestamptz), CAST(:end AS timestamptz), '[)')
            FOR UPDATE
            """, nativeQuery = true)
    List<Booking> lockStaleOverlappingHolds(@Param("resourceId") UUID resourceId, @Param("start") Instant start,
            @Param("end") Instant end, @Param("now") Instant now);

    /**
     * A batch of due holds for the expiry worker (BOOK-04). {@code SKIP LOCKED} lets several
     * worker instances run without blocking on, or double-processing, the same rows; rows
     * locked by a booking transaction are simply picked up on the next run.
     */
    @Query(value = """
            SELECT * FROM bookings
            WHERE status = 'HELD' AND hold_expires_at <= CAST(:now AS timestamptz)
            ORDER BY hold_expires_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Booking> lockDueHolds(@Param("now") Instant now, @Param("limit") int limit);

    /** Active bookings of a resource overlapping {@code [from, to)}: used by availability reads. */
    @Query(value = """
            SELECT * FROM bookings
            WHERE resource_id = :resourceId
              AND status IN ('HELD', 'CONFIRMED')
              AND tstzrange(start_at, end_at, '[)') && tstzrange(CAST(:from AS timestamptz), CAST(:to AS timestamptz), '[)')
            ORDER BY start_at
            """, nativeQuery = true)
    List<Booking> findActiveOverlapping(@Param("resourceId") UUID resourceId, @Param("from") Instant from,
            @Param("to") Instant to);
}
