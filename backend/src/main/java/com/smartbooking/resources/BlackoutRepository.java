package com.smartbooking.resources;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BlackoutRepository extends JpaRepository<Blackout, UUID> {

    /**
     * Blackouts of one resource that overlap {@code [from, to)}. Written with the same
     * {@code tstzrange(..., '[)') &&} expression as {@code resource_blackouts_period_idx}
     * so PostgreSQL can use that GiST index. Half-open: a blackout ending exactly at
     * {@code from} does not overlap.
     */
    @Query(value = """
            SELECT * FROM resource_blackouts
            WHERE resource_id = :resourceId
              AND tstzrange(starts_at, ends_at, '[)') && tstzrange(CAST(:from AS timestamptz), CAST(:to AS timestamptz), '[)')
            ORDER BY starts_at
            """, nativeQuery = true)
    List<Blackout> findOverlapping(@Param("resourceId") UUID resourceId, @Param("from") Instant from,
            @Param("to") Instant to);
}
