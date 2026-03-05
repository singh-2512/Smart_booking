package com.smartbooking.resources;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ResourceRepository extends JpaRepository<Resource, UUID> {

    /** Loads the resource with its operating hours in one query (no lazy round trip). */
    @EntityGraph(attributePaths = "operatingHours")
    Optional<Resource> findWithHoursById(UUID id);
}
