package com.smartbooking.users;

import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own account (AUTH-09; profile updates and sessions follow in AUTH-T005). */
@RestController
@RequestMapping("/api/v1/users")
public class UsersController {

    private final UserRepository users;

    public UsersController(UserRepository users) {
        this.users = users;
    }

    /** Identity comes only from the verified token's subject, never from request input. */
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        UUID userId = UUID.fromString(jwt.getSubject());
        return users.findById(userId)
                .map(UserResponse::from)
                .orElseThrow(() -> new ApiException(ProblemType.AUTHENTICATION_REQUIRED,
                        "The account for this token no longer exists."));
    }
}
