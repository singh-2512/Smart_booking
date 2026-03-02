package com.smartbooking.users;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, UUID> {

    /** Expects an already normalised address ({@link User#normaliseEmail}). */
    Optional<User> findByEmail(String email);
}
