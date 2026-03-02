package com.smartbooking.users;

import java.util.UUID;

/** Public view of an account; never includes the password hash. */
public record UserResponse(UUID id, String email, String displayName, Role role, boolean emailVerified) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.isEmailVerified());
    }
}
