package com.smartbooking.users;

/**
 * Account roles (AUTH-08). Stored as text and checked by the {@code users_role_valid}
 * constraint; carried in the access token's {@code roles} claim and mapped to
 * Spring Security authorities {@code ROLE_CUSTOMER} / {@code ROLE_ADMIN}.
 */
public enum Role {
    CUSTOMER,
    ADMIN
}
