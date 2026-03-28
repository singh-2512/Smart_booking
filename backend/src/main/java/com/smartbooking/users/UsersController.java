package com.smartbooking.users;

import com.smartbooking.auth.RefreshTokenService;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.security.JwtTokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own account (AUTH-09). Identity comes only from the verified token. */
@ApiProcess
@RestController
@RequestMapping("/api/v1/users/me")
public class UsersController {

    private final AccountService accounts;

    public UsersController(AccountService accounts) {
        this.accounts = accounts;
    }

    public record UpdateProfileRequest(@NotBlank @Size(max = 100) String displayName) {
    }

    public record ChangePasswordRequest(@NotNull String currentPassword, @NotNull String newPassword) {

        @Override
        public String toString() {
            return "ChangePasswordRequest[***]";
        }
    }

    public record SessionResponse(UUID id, Instant startedAt, Instant lastUsedAt, Instant expiresAt, String userAgent,
            boolean current) {
    }

    @GetMapping
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return accounts.me(userId(jwt));
    }

    @PatchMapping
    public UserResponse update(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody UpdateProfileRequest request) {
        return accounts.rename(userId(jwt), request.displayName());
    }

    @PostMapping("/password")
    public ResponseEntity<Void> changePassword(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ChangePasswordRequest request) {
        accounts.changePassword(userId(jwt), sessionId(jwt), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sessions")
    public List<SessionResponse> sessions(@AuthenticationPrincipal Jwt jwt) {
        UUID current = sessionId(jwt);
        return accounts.sessions(userId(jwt)).stream()
                .map((RefreshTokenService.Session s) -> new SessionResponse(s.familyId(), s.startedAt(), s.lastUsedAt(),
                        s.expiresAt(), s.userAgent(), s.familyId().equals(current)))
                .toList();
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID sessionId) {
        accounts.revokeSession(userId(jwt), sessionId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/sessions")
    public ResponseEntity<Void> revokeAll(@AuthenticationPrincipal Jwt jwt) {
        accounts.revokeAllSessions(userId(jwt));
        return ResponseEntity.noContent().build();
    }

    private static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    private static UUID sessionId(Jwt jwt) {
        String sid = jwt.getClaimAsString(JwtTokenService.SESSION_CLAIM);
        return sid == null ? null : UUID.fromString(sid);
    }
}
